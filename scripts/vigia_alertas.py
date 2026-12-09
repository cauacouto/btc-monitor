"""Vigia de alertas: pega alertas novos do Grafana, chama o Claude Code para investigar
(e abrir PR quando a causa é código) e manda o diagnóstico no bot de dev.

Roda a cada 5 minutos pelo Agendador do Windows (scripts/instalar-vigia.ps1), sob `doppler run`.
Só biblioteca padrão. Desenho: docs/superpowers/specs/2026-12-09-vigia-alertas-design.md
"""

from __future__ import annotations

import base64
import json
import logging
import os
import re
import subprocess
import urllib.error
import urllib.parse
import urllib.request
from collections.abc import Mapping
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
    for trecho in reversed(re.findall(r'\{[^{}]*"acao"[^{}]*\}', envelope["result"])):
        try:
            dados = json.loads(trecho)
        except ValueError:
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
    except (urllib.error.URLError, OSError) as erro:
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


_PEDACOS_SECRETOS = ("TOKEN", "KEY", "PASSWORD", "SECRET", "DB_")


def ambiente_do_agente(env: Mapping[str, str]) -> dict[str, str]:
    return {nome: valor for nome, valor in env.items()
            if nome == "GRAFANA_SENHA" or not any(p in nome.upper() for p in _PEDACOS_SECRETOS)}


_PERMITIDAS = ("Read,Edit,Write,Grep,Glob,Bash(curl:*),Bash(docker ps:*),Bash(docker logs:*),Bash(./mvnw:*),"
               "Bash(git:*),Bash(gh pr list:*),Bash(gh pr view:*),Bash(gh pr create:*)")
_PROIBIDAS = ("Bash(git push --force:*),Bash(git push -f:*),Bash(git push origin main:*),"
              "Bash(gh pr merge:*),Bash(ssh:*)")


def comando_agente(claude: str) -> list[str]:
    return [claude, "-p", "--output-format", "json", "--max-turns", "60",
            "--allowedTools", _PERMITIDAS, "--disallowedTools", _PROIBIDAS]


def rodar_agente(cmd: list[str], prompt: str, cwd: Path, env: dict, caminho_log: Path,
                 timeout_s: int = 1800) -> str:
    caminho_log.parent.mkdir(parents=True, exist_ok=True)
    try:
        feito = subprocess.run(cmd, input=prompt, cwd=cwd, env=env, capture_output=True, text=True,
                               encoding="utf-8", errors="replace", timeout=timeout_s)
    except subprocess.TimeoutExpired:
        caminho_log.write_text(f"Agente parado: tempo esgotado ({timeout_s}s).\n", encoding="utf-8")
        return ""
    except OSError as erro:
        caminho_log.write_text(f"Agente não iniciou: {type(erro).__name__}: {erro}\n", encoding="utf-8")
        return ""
    caminho_log.write_text(
        f"código de saída: {feito.returncode}\n\n## stdout\n{feito.stdout}\n\n## stderr\n{feito.stderr}\n",
        encoding="utf-8")
    return feito.stdout
