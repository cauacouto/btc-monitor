"""Vigia de alertas: pega alertas novos do Grafana, chama o Claude Code para investigar
(e abrir PR quando a causa é código) e manda o diagnóstico no bot de dev.

Roda a cada 5 minutos pelo Agendador do Windows (scripts/instalar-vigia.ps1), sob `doppler run`.
Só biblioteca padrão. Desenho: docs/superpowers/specs/2026-12-09-vigia-alertas-design.md
"""

from __future__ import annotations

import argparse
import base64
import json
import logging
import logging.handlers
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path

log = logging.getLogger("vigia")

# Brasil sem horário de verão desde 2019; zoneinfo não tem base no Windows sem o pacote tzdata.
BRASILIA = timezone(timedelta(hours=-3))
LIMITE_ESTADO = 200
LIMITE_MENSAGEM = 4000
ACOES = {"pr", "pr_existente", "sem_pr", "falha"}


@dataclass(frozen=True)
class Disparo:
    chave: str
    regra_uid: str
    titulo: str
    resumo: str
    inicio: datetime
    bruto: dict


@dataclass(frozen=True)
class Resultado:
    acao: str
    causa: str
    pr: str | None
    proximo_passo: str


def _data_grafana(texto: str) -> datetime:
    return datetime.fromisoformat(texto.replace("Z", "+00:00")).astimezone(timezone.utc)


def disparos_ativos(alertas: list[dict]) -> list[Disparo]:
    disparos = []
    for a in alertas:
        if a.get("status", {}).get("state") != "active":
            continue
        rotulos = a.get("labels", {})
        disparos.append(Disparo(
            chave=f"{a['fingerprint']}@{a['startsAt']}",
            regra_uid=rotulos.get("__alert_rule_uid__", "desconhecida"),
            titulo=rotulos.get("alertname", "Alerta sem nome"),
            resumo=a.get("annotations", {}).get("summary", ""),
            inicio=_data_grafana(a["startsAt"]),
            bruto=a,
        ))
    return disparos


def escolher_novo(disparos: list[Disparo], tratados: set[str]) -> Disparo | None:
    novos = [d for d in disparos if d.chave not in tratados]
    return min(novos, key=lambda d: d.inicio) if novos else None


def _ler_lista_estado(caminho: Path) -> list[str]:
    if not caminho.exists():
        return []
    try:
        dados = json.loads(caminho.read_text(encoding="utf-8"))
        return [str(c) for c in dados["tratados"]]
    except (ValueError, KeyError, TypeError):
        log.warning("Estado corrompido em %s; recomeçando vazio", caminho)
        os.replace(caminho, caminho.with_name(caminho.name + ".corrompido"))
        return []


def carregar_estado(caminho: Path) -> set[str]:
    return set(_ler_lista_estado(caminho))


def salvar_estado(caminho: Path, tratados: set[str]) -> None:
    # A ordem vem do arquivo (mais antigos primeiro); chaves novas entram no fim.
    lista = [c for c in _ler_lista_estado(caminho) if c in tratados]
    ja = set(lista)
    lista += sorted(c for c in tratados if c not in ja)
    caminho.parent.mkdir(parents=True, exist_ok=True)
    temporario = caminho.with_name(caminho.name + ".tmp")
    temporario.write_text(json.dumps({"tratados": lista[-LIMITE_ESTADO:]}, ensure_ascii=False),
                          encoding="utf-8")
    os.replace(temporario, caminho)


def nome_branch(d: Disparo, agora: datetime) -> str:
    return f"fix/alerta-{d.regra_uid}-{agora.astimezone(BRASILIA):%Y%m%d-%H%M}"


def ler_resultado(saida: str, caminho_log: str) -> Resultado:
    falha = Resultado("falha", "O agente não devolveu um diagnóstico legível.", None,
                      f"Veja o log: {caminho_log}")
    try:
        envelope = json.loads(saida)
    except ValueError:
        return falha
    if not isinstance(envelope, dict) or envelope.get("is_error") or not isinstance(envelope.get("result"), str):
        return falha
    # Da direita para a esquerda: o primeiro objeto JSON válido com "acao" é o último da resposta.
    # (Causa com PromQL/LogQL tem chaves, então nada de regex.)
    texto, decodificador = envelope["result"], json.JSONDecoder()
    for inicio in reversed([m.start() for m in re.finditer(r"\{", texto)]):
        try:
            dados, _ = decodificador.raw_decode(texto, inicio)
        except ValueError:
            continue
        if not isinstance(dados, dict) or "acao" not in dados:
            continue
        if dados.get("acao") not in ACOES - {"falha"}:
            return falha
        return Resultado(dados["acao"], str(dados.get("causa", "")), dados.get("pr") or None,
                         str(dados.get("proximo_passo", "")))
    return falha


def montar_mensagem(d: Disparo, ambiente: str, r: Resultado) -> str:
    final = {
        "pr": f"PR aberto: {r.pr}",
        "pr_existente": f"Já existe PR: {r.pr}",
        "sem_pr": f"Sem PR. Próximo passo: {r.proximo_passo}",
        "falha": f"⚠️ Investigação falhou. {r.proximo_passo}",
    }[r.acao]
    cabecalho = f"🔎 {d.titulo} ({ambiente}) — desde {d.inicio.astimezone(BRASILIA):%d/%m %H:%M} (Brasília)"
    texto = f"{cabecalho}\n{d.resumo}\n\nCausa: {r.causa}\n{final}"
    if len(texto) <= LIMITE_MENSAGEM:
        return texto
    # Corta a causa, que é a parte longa, mantendo a linha final (link do PR / próximo passo).
    sobra = LIMITE_MENSAGEM - len(texto) + len(r.causa) - 1
    return f"{cabecalho}\n{d.resumo}\n\nCausa: {r.causa[:max(sobra, 0)]}…\n{final}"[:LIMITE_MENSAGEM]


# ---------------------------------------------------------------- integrações

class GrafanaIndisponivel(Exception):
    """Grafana fora do ar, túnel fechado, credencial errada ou resposta inesperada."""


def buscar_alertas(url: str, usuario: str, senha: str, timeout: float = 10) -> list[dict]:
    pedido = urllib.request.Request(
        f"{url.rstrip('/')}/api/alertmanager/grafana/api/v2/alerts?active=true&silenced=false&inhibited=false")
    credencial = base64.b64encode(f"{usuario}:{senha}".encode("utf-8")).decode("ascii")
    pedido.add_header("Authorization", f"Basic {credencial}")
    try:
        with urllib.request.urlopen(pedido, timeout=timeout) as resposta:
            corpo = resposta.read()
    except urllib.error.HTTPError as erro:
        raise GrafanaIndisponivel(f"Grafana respondeu HTTP {erro.code}") from None
    except (urllib.error.URLError, OSError) as erro:
        raise GrafanaIndisponivel(f"Grafana inacessível: {type(erro).__name__}") from None
    try:
        alertas = json.loads(corpo)  # bytes: o json decodifica como UTF-8
    except ValueError:
        raise GrafanaIndisponivel("Grafana devolveu algo que não é JSON") from None
    if not isinstance(alertas, list):
        raise GrafanaIndisponivel("Grafana devolveu um formato inesperado")
    return alertas


def enviar_telegram(token: str, chat_id: str, texto: str, api_base: str = "https://api.telegram.org",
                    timeout: float = 10) -> bool:
    dados = urllib.parse.urlencode({"chat_id": chat_id, "text": texto}).encode("utf-8")
    # Nunca logar a URL nem str(erro) de URLError: a URL contém o token.
    try:
        with urllib.request.urlopen(f"{api_base}/bot{token}/sendMessage", data=dados, timeout=timeout):
            return True
    except urllib.error.HTTPError as erro:
        log.warning("Telegram recusou: HTTP %s", erro.code)
    except Exception as erro:  # noqa: BLE001 — ex.: InvalidURL com token mal colado; a mensagem tem o token
        log.warning("Telegram inacessível: %s", type(erro).__name__)
    return False


def adquirir_trava(caminho: Path, agora: float, validade_s: int = 2400) -> bool:
    caminho.parent.mkdir(parents=True, exist_ok=True)
    try:
        fd = os.open(caminho, os.O_CREAT | os.O_EXCL | os.O_WRONLY)
    except FileExistsError:
        try:
            criada = float(caminho.read_text(encoding="utf-8"))
        except (ValueError, OSError):
            criada = float("-inf")  # trava ilegível: tratada como órfã
        if agora - criada <= validade_s:
            return False
        log.warning("Trava órfã de %s; reassumindo", caminho)
        caminho.write_text(str(agora), encoding="utf-8")
        return True
    with os.fdopen(fd, "w", encoding="utf-8") as arquivo:
        arquivo.write(str(agora))
    return True


def liberar_trava(caminho: Path) -> None:
    caminho.unlink(missing_ok=True)


def _git(repo: Path, *args: str) -> None:
    subprocess.run(["git", "-C", str(repo), *args], check=True, capture_output=True, text=True)


def preparar_worktree(repo: Path, destino: Path, branch: str) -> None:
    _git(repo, "fetch", "-q", "origin", "main")
    destino.parent.mkdir(parents=True, exist_ok=True)
    _git(repo, "worktree", "add", "-q", "-b", branch, str(destino), "origin/main")


def remover_worktree(repo: Path, destino: Path, branch: str, apagar_branch: bool) -> None:
    comandos = [("worktree", "remove", "--force", str(destino))]
    if apagar_branch:
        comandos.append(("branch", "-D", branch))
    for args in comandos:
        try:
            _git(repo, *args)
        except subprocess.CalledProcessError as erro:
            log.warning("git %s falhou: %s", args[0], (erro.stderr or "").strip())


_PEDACOS_SECRETOS = ("TOKEN", "KEY", "PASSWORD", "SENHA", "SECRET", "DB_")


def ambiente_do_agente(env: Mapping[str, str]) -> dict[str, str]:
    return {nome: valor for nome, valor in env.items()
            if nome == "GRAFANA_TOKEN" or not any(p in nome.upper() for p in _PEDACOS_SECRETOS)}


# Git só com os subcomandos necessários: push apenas da própria branch (a main ainda é protegida no GitHub).
_GIT_COMMIT = "git -c user.name=cauacouto -c user.email=157544728+cauacouto@users.noreply.github.com commit"
_PERMITIDAS = ("Read", "Edit", "Write", "Grep", "Glob", "Bash(curl:*)", "Bash(docker ps:*)", "Bash(docker logs:*)",
               "Bash(./mvnw:*)", "Bash(git status:*)", "Bash(git diff:*)", "Bash(git log:*)", "Bash(git show:*)",
               "Bash(git add:*)", f"Bash({_GIT_COMMIT}:*)", "Bash(gh pr list:*)", "Bash(gh pr view:*)",
               "Bash(gh pr create:*)")
_PROIBIDAS = ("Bash(git push --force:*),Bash(git push -f:*),Bash(git push origin main:*),"
              "Bash(gh pr merge:*),Bash(ssh:*)")


def comando_agente(claude: str, branch: str) -> list[str]:
    permitidas = ",".join((*_PERMITIDAS, f"Bash(git push -u origin {branch})"))
    return [claude, "-p", "--output-format", "json", "--max-turns", "60",
            "--allowedTools", permitidas, "--disallowedTools", _PROIBIDAS]


def _matar_arvore(processo: subprocess.Popen) -> None:
    """Mata o agente e tudo que ele abriu (bash, curl, mvnw, java)."""
    if os.name == "nt":
        subprocess.run(["taskkill", "/T", "/F", "/PID", str(processo.pid)], capture_output=True)
    else:
        try:
            os.killpg(processo.pid, 9)
        except ProcessLookupError:
            pass
    processo.wait()


def rodar_agente(cmd: list[str], prompt: str, cwd: Path, env: dict, caminho_log: Path,
                 timeout_s: int = 1800) -> str:
    caminho_log.parent.mkdir(parents=True, exist_ok=True)
    # Arquivos em vez de pipes: um neto que herde a saída não segura a leitura depois do timeout.
    base = caminho_log.with_suffix("")
    entrada, arq_saida, arq_erro = (base.with_name(f"{base.name}.{s}") for s in ("prompt", "stdout", "stderr"))
    entrada.write_text(prompt, encoding="utf-8")
    separado = ({"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP} if os.name == "nt"
                else {"start_new_session": True})
    estado = ""
    try:
        with open(entrada, "rb") as e, open(arq_saida, "wb") as s, open(arq_erro, "wb") as r:
            processo = subprocess.Popen(cmd, stdin=e, stdout=s, stderr=r, cwd=cwd, env=env, **separado)
            try:
                estado = f"código de saída: {processo.wait(timeout=timeout_s)}"
            except subprocess.TimeoutExpired:
                _matar_arvore(processo)
                estado = f"Agente parado: tempo esgotado ({timeout_s}s)."
    except OSError as erro:
        caminho_log.write_text(f"Agente não iniciou: {type(erro).__name__}: {erro}\n", encoding="utf-8")
        return ""
    finally:
        entrada.unlink(missing_ok=True)
    saida = arq_saida.read_text(encoding="utf-8", errors="replace")
    erros = arq_erro.read_text(encoding="utf-8", errors="replace")
    arq_saida.unlink(missing_ok=True)
    arq_erro.unlink(missing_ok=True)
    caminho_log.write_text(f"{estado}\n\n## stdout\n{saida}\n\n## stderr\n{erros}\n", encoding="utf-8")
    return "" if "tempo esgotado" in estado else saida


# ---------------------------------------------------------------- orquestração

MODELO_PROMPT = Path(__file__).resolve().parent / "vigia-alertas.prompt.md"
REPO = Path(__file__).resolve().parent.parent
PORTA_PADRAO = {"dev": "http://127.0.0.1:3000", "prd": "http://127.0.0.1:3001"}


def montar_prompt(modelo: str, d: Disparo, ambiente: str, grafana_url: str, branch: str) -> str:
    trocas = {
        "{{ALERTA_JSON}}": json.dumps(d.bruto, ensure_ascii=False, indent=2),
        "{{AMBIENTE}}": ambiente,
        "{{GRAFANA_URL}}": grafana_url,
        "{{BRANCH}}": branch,
        "{{REGRA_UID}}": d.regra_uid,
    }
    for marcador, valor in trocas.items():
        modelo = modelo.replace(marcador, valor)
    return modelo


def _configurar_log(vigia_dir: Path) -> None:
    vigia_dir.mkdir(parents=True, exist_ok=True)
    for handler in list(log.handlers):
        log.removeHandler(handler)
        handler.close()
    handler = logging.handlers.RotatingFileHandler(vigia_dir / "vigia.log", maxBytes=1_000_000, backupCount=3,
                                                   encoding="utf-8")
    handler.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(message)s"))
    log.addHandler(handler)
    log.setLevel(logging.INFO)


def _investigar(d: Disparo, ambiente: str, env: Mapping[str, str], url: str,
                vigia_dir: Path, agora: datetime) -> Resultado:
    branch = nome_branch(d, agora)
    pasta = branch.replace("/", "_")
    destino = vigia_dir / "trabalho" / pasta
    caminho_log = vigia_dir / "logs" / f"{pasta}.log"
    claude = shutil.which("claude")
    if not claude:
        return Resultado("falha", "Claude Code não encontrado no PATH.", None, "Instale/logue o Claude Code.")
    preparar_worktree(REPO, destino, branch)
    r = Resultado("falha", "Investigação interrompida.", None, f"Veja o log: {caminho_log}")
    try:
        prompt = montar_prompt(MODELO_PROMPT.read_text(encoding="utf-8"), d, ambiente, url, branch)
        # O agente nunca recebe a senha admin: em dev usa o acesso anônimo (Viewer), em prd um token
        # de service account Viewer (GRAFANA_VIGIA_TOKEN no Doppler prd).
        env_agente = ambiente_do_agente({**env, "GRAFANA_URL": url, "VIGIA_AMBIENTE": ambiente,
                                         "GRAFANA_TOKEN": env.get("GRAFANA_VIGIA_TOKEN", "")})
        log.info("Investigando %s na branch %s", d.chave, branch)
        r = ler_resultado(rodar_agente(comando_agente(claude, branch), prompt, destino, env_agente, caminho_log),
                          str(caminho_log))
        return r
    finally:
        remover_worktree(REPO, destino, branch, apagar_branch=r.acao != "pr")


def principal(argv: list[str] | None = None, env: Mapping[str, str] = os.environ,
              agora: Callable[[], datetime] = lambda: datetime.now(timezone.utc)) -> int:
    ambiente = _ler_args(argv).ambiente
    vigia_dir = Path(env.get("VIGIA_DIR") or Path(env.get("LOCALAPPDATA", Path.home())) / "btc-monitor" / "vigia")
    _configurar_log(vigia_dir)

    token, chat = env.get("OPS_TELEGRAM_BOT_TOKEN"), env.get("OPS_TELEGRAM_CHAT_ID")
    if not token or not chat:
        log.error("OPS_TELEGRAM_BOT_TOKEN/OPS_TELEGRAM_CHAT_ID ausentes (rode sob doppler run)")
        return 2
    # prd vem pelo túnel ssh -L 3001:localhost:3000, para não colidir com o Grafana de dev na 3000.
    url = env.get("GRAFANA_URL", PORTA_PADRAO[ambiente])
    usuario = env.get("GRAFANA_USUARIO", "admin")
    senha = env.get("GRAFANA_SENHA") or env.get("GRAFANA_ADMIN_PASSWORD") or ("admin" if ambiente == "dev" else "")
    if not senha:
        log.error("Sem senha do Grafana para %s (GRAFANA_SENHA ou GRAFANA_ADMIN_PASSWORD)", ambiente)
        return 2
    if ambiente == "prd" and not env.get("GRAFANA_VIGIA_TOKEN"):
        log.warning("Sem GRAFANA_VIGIA_TOKEN: o agente não conseguirá consultar o Grafana de prd")

    try:
        alertas = buscar_alertas(url, usuario, senha)
    except GrafanaIndisponivel as erro:
        log.info("%s; nada a fazer", erro)
        return 0
    caminho_estado = vigia_dir / "estado.json"
    tratados = carregar_estado(caminho_estado)
    d = escolher_novo(disparos_ativos(alertas), tratados)
    if d is None:
        log.info("Nenhum disparo novo (%d alertas ativos)", len(alertas))
        return 0
    trava = vigia_dir / "vigia.lock"
    if not adquirir_trava(trava, time.time()):
        log.info("Outra investigação em andamento; %s fica para a próxima", d.chave)
        return 0

    codigo = 0
    try:
        try:
            r = _investigar(d, ambiente, env, url, vigia_dir, agora())
        except Exception as erro:  # noqa: BLE001 — qualquer erro vira aviso no Telegram
            log.exception("Erro investigando %s", d.chave)
            r = Resultado("falha", f"Erro no vigia: {type(erro).__name__}", None,
                          f"Veja {vigia_dir / 'vigia.log'}")
            codigo = 1
        if not enviar_telegram(token, chat, montar_mensagem(d, ambiente, r)):
            log.error("Diagnóstico de %s não chegou ao Telegram: %s", d.chave, r)
        tratados.add(d.chave)
        salvar_estado(caminho_estado, tratados)
        log.info("Disparo %s tratado: %s", d.chave, r.acao)
    finally:
        liberar_trava(trava)
    return codigo


def _ler_args(argv: list[str] | None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Vigia de alertas do btc-monitor")
    parser.add_argument("--ambiente", choices=["dev", "prd"], default="dev")
    return parser.parse_args(argv)


if __name__ == "__main__":
    sys.exit(principal())
