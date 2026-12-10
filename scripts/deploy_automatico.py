"""Deploy automático: a VM sobe sozinha cada commit novo da main com os 4 checks do CI verdes.

Roda a cada 2 minutos por um timer systemd na VM (scripts/instalar-deploy-automatico.sh), sob
`doppler run`. Avisa o resultado só no bot de ops (OPS_TELEGRAM_*). O GitHub não tem nenhum
acesso à VM: é ela que pergunta. Só biblioteca padrão.
Desenho: docs/superpowers/specs/2026-12-10-deploy-automatico-design.md
"""

from __future__ import annotations

import argparse
import json
import logging
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path

from vigia_alertas import enviar_telegram

log = logging.getLogger("deploy")

REPO = "cauacouto/btc-monitor"
CHECKS_EXIGIDOS = (
    "Lint (Checkstyle)",
    "Testes unitários e cobertura",
    "Integração (Postgres + Kafka)",
    "Segurança (Trivy)",
)
LIMITE_MENSAGEM = 4000
LIMITE_COMMITS = 50
COMPOSE = ["docker", "compose", "-f", "docker-compose.prod.yml"]
AVISO_CI_INCOMPLETO = timedelta(minutes=60)
RECONSULTA_VERMELHO = timedelta(minutes=10)
MAX_TENTATIVAS = 2
PROBLEMA_PERSISTENTE = timedelta(hours=1)


class GithubIndisponivel(Exception):
    """API do GitHub fora, com limite estourado ou respondendo algo inesperado: tenta na próxima rodada."""


# ---------- regras do CI ----------

def avaliar_ci(check_runs: list[dict]) -> tuple[str, list[str]]:
    """("verde", []), ("pendente", nomes) ou ("vermelho", nomes). Vale o run mais recente de cada nome."""
    recentes: dict[str, dict] = {}
    for r in check_runs:
        nome = r.get("name")
        if nome in CHECKS_EXIGIDOS and (nome not in recentes or r.get("id", 0) > recentes[nome].get("id", 0)):
            recentes[nome] = r
    vermelhos, pendentes = [], []
    for nome in CHECKS_EXIGIDOS:
        r = recentes.get(nome)
        if r is None or r.get("status") != "completed":
            pendentes.append(nome)
        elif r.get("conclusion") != "success":
            vermelhos.append(nome)
    if vermelhos:
        return "vermelho", vermelhos
    if pendentes:
        return "pendente", pendentes
    return "verde", []


# ---------- estado ----------

def _estado_vazio() -> dict:
    return {"no_ar": None, "commits": {}}


def _data_valida(texto) -> bool:
    try:
        datetime.fromisoformat(texto)
    except (TypeError, ValueError):
        return False
    return True


def _registro_valido(reg) -> bool:
    return (isinstance(reg, dict) and _data_valida(reg.get("visto_em"))
            and ("verificado_em" not in reg or _data_valida(reg["verificado_em"])))


def carregar_estado(caminho: Path) -> dict:
    """Lê o estado. Um registro corrompido é descartado sozinho, sem travar as rodadas seguintes."""
    try:
        estado = json.loads(caminho.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return _estado_vazio()
    if (not isinstance(estado, dict) or not isinstance(estado.get("commits"), dict)
            or not (estado.get("no_ar") is None or isinstance(estado.get("no_ar"), str))):
        return _estado_vazio()
    estado["commits"] = {sha: reg for sha, reg in estado["commits"].items() if _registro_valido(reg)}
    problema = estado.get("problema")
    if problema is not None and not (isinstance(problema, dict) and isinstance(problema.get("tipo"), str)
                                     and _data_valida(problema.get("desde"))):
        del estado["problema"]
    return estado


def salvar_estado(caminho: Path, estado: dict) -> None:
    commits = estado.get("commits", {})
    while len(commits) > LIMITE_COMMITS:
        del commits[next(iter(commits))]  # dict mantém a ordem de inserção: sai o mais antigo
    caminho.parent.mkdir(parents=True, exist_ok=True)
    temporario = caminho.with_name(caminho.name + ".tmp")
    temporario.write_text(json.dumps(estado, ensure_ascii=False, indent=1), encoding="utf-8")
    os.replace(temporario, caminho)


# ---------- mensagens ----------

def _curto(sha: str) -> str:
    return sha[:7]


def _cortar(texto: str) -> str:
    return texto if len(texto) <= LIMITE_MENSAGEM else texto[:LIMITE_MENSAGEM]


def _duracao(segundos: float) -> str:
    minutos, seg = divmod(int(round(segundos)), 60)
    return f"{minutos} min {seg} s" if minutos else f"{seg} s"


def mensagem_sucesso(sha: str, titulo: str, duracao_s: float) -> str:
    return _cortar(f"✅ deploy {_curto(sha)} no ar\n{titulo}\nem {_duracao(duracao_s)}")


_SITUACAO_POR_ETAPA = {
    "deploy.sh": "Em geral o build quebra antes da subida, e a versão anterior deve continuar no ar "
                 "(confira com docker compose ps).",
    "saúde": "A versão NOVA está rodando e não ficou saudável. Para voltar atrás, veja a "
             "seção 9 de docs/deploy-oracle.md.",
    "interrompido": "Estado incerto: confira com docker compose ps o que está rodando.",
    "tempo esgotado": "Estado incerto: o deploy passou de 40 min e foi interrompido no meio. "
                      "Confira com docker compose ps o que está rodando.",
}


def mensagem_falha(sha: str, titulo: str, etapa: str, saida: str) -> str:
    situacao = _SITUACAO_POR_ETAPA.get(etapa, _SITUACAO_POR_ETAPA["interrompido"])
    cabecalho = (f"❌ deploy {_curto(sha)} falhou ({etapa})\n{titulo}\n{situacao}\n"
                 "Este commit não será tentado de novo: o próximo merge ou ./scripts/deploy.sh tentam.\n\n")
    espaco = LIMITE_MENSAGEM - len(cabecalho)
    return cabecalho + saida[-espaco:] if espaco > 0 else _cortar(cabecalho)


def mensagem_ci_vermelho(sha: str, titulo: str, checks: list[str]) -> str:
    return _cortar(f"⛔ {_curto(sha)} não sobe: CI vermelho\n{titulo}\nfalharam: {', '.join(checks)}")


def mensagem_ci_incompleto(sha: str, titulo: str, minutos: int) -> str:
    return _cortar(f"⏳ {_curto(sha)} sem CI completo há {minutos} min\n{titulo}\n"
                   "Confira o Actions: algum check não rodou ou mudou de nome.")


def mensagem_problema(tipo: str, minutos: int) -> str:
    return _cortar(f"⚠️ deploy automático parado há {minutos} min: {tipo}\n"
                   "Os merges não estão subindo. Na VM: journalctl -u btc-monitor-deploy -n 50")


def mensagem_problema_resolvido(tipo: str) -> str:
    return _cortar(f"🔁 deploy automático voltou a funcionar ({tipo} resolvido)")


# ---------- integrações ----------

def buscar_check_runs(sha: str, api_base: str = "https://api.github.com", timeout: float = 10) -> list[dict]:
    pedido = urllib.request.Request(
        f"{api_base}/repos/{REPO}/commits/{sha}/check-runs?per_page=100",
        headers={"Accept": "application/vnd.github+json", "User-Agent": "btc-monitor-deploy"})
    try:
        with urllib.request.urlopen(pedido, timeout=timeout) as resposta:
            corpo = json.loads(resposta.read())
    except urllib.error.HTTPError as erro:
        raise GithubIndisponivel(f"GitHub respondeu HTTP {erro.code}") from None
    except ValueError:
        raise GithubIndisponivel("GitHub devolveu algo que não é JSON") from None
    except OSError as erro:  # URLError, timeout, conexão recusada
        raise GithubIndisponivel(f"GitHub inacessível: {type(erro).__name__}") from None
    runs = corpo.get("check_runs") if isinstance(corpo, dict) else None
    if not isinstance(runs, list):
        raise GithubIndisponivel("GitHub devolveu um formato inesperado")
    return runs


def _git(repo: Path, executar, *args: str) -> str:
    return executar(["git", *args], cwd=repo, check=True, capture_output=True, text=True,
                    timeout=60).stdout.strip()


def sha_remoto(repo: Path, executar) -> str:
    _git(repo, executar, "fetch", "-q", "origin", "main")
    return _git(repo, executar, "rev-parse", "origin/main")


def titulo_commit(repo: Path, sha: str, executar) -> str:
    return _git(repo, executar, "log", "-1", "--format=%s", sha)


def rodar_deploy(repo: Path, sha: str, saida: Path, executar, timeout_s: int = 2400) -> str:
    """Roda o deploy.sh. Devolve "ok", "falhou", "superado" (repo já à frente do SHA) ou "tempo_esgotado".

    O `timeout` do coreutils mata o grupo de processos inteiro (o docker compose junto, não só o sh).
    O timeout do Python é só a rede de segurança, se o próprio `timeout` travar.
    """
    saida.parent.mkdir(parents=True, exist_ok=True)
    with saida.open("w", encoding="utf-8") as arquivo:
        try:
            r = executar(["timeout", "--kill-after=60", str(timeout_s), "./scripts/deploy.sh", sha], cwd=repo,
                         stdout=arquivo, stderr=subprocess.STDOUT, text=True, timeout=timeout_s + 120)
        except subprocess.TimeoutExpired:
            arquivo.write(f"\ndeploy.sh passou de {timeout_s} s e foi interrompido\n")
            return "tempo_esgotado"
        except OSError as erro:
            arquivo.write(f"\nnão deu para rodar o deploy.sh: {type(erro).__name__}: {erro}\n")
            return "falhou"
    if r.returncode in (124, 137):
        with saida.open("a", encoding="utf-8") as arquivo:
            arquivo.write(f"\ndeploy.sh passou de {timeout_s} s e foi interrompido\n")
        return "tempo_esgotado"
    return {0: "ok", 3: "superado"}.get(r.returncode, "falhou")


def ultimas_linhas(caminho: Path, n: int = 20) -> str:
    try:
        linhas = caminho.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return ""
    return "\n".join(linhas[-n:])


def _docker(repo: Path, executar, cmd: list[str]) -> str:
    """Saída do comando, ou "" se ele falhar, travar ou nem rodar: a checagem de saúde tenta de novo."""
    try:
        r = executar(cmd, cwd=repo, capture_output=True, encoding="utf-8", errors="replace", timeout=60)
    except (subprocess.SubprocessError, OSError) as erro:
        log.warning("docker não respondeu: %s", type(erro).__name__)
        return ""
    return r.stdout if r.returncode == 0 else ""


def app_saudavel(repo: Path, inicio: datetime, executar, dormir: Callable[[float], None],
                 espera_s: int = 180, intervalo_s: int = 10) -> tuple[bool, str]:
    """Contêiner app rodando, sem reiniciar e com "preço coletado" no log desde o início do deploy.

    Não exige contêiner novo: num commit só de docs o compose não recria a app.
    """
    desde = inicio.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    reinicios_iniciais = None
    status = "desconhecido"
    for tentativa in range(espera_s // intervalo_s):
        if tentativa:
            dormir(intervalo_s)
        contêiner = _docker(repo, executar, [*COMPOSE, "ps", "-q", "app"]).strip()
        if contêiner:
            partes = _docker(repo, executar, ["docker", "inspect", "-f", "{{.State.Status}} {{.RestartCount}}",
                                              contêiner]).split()
            if len(partes) == 2 and partes[1].isdigit():
                status, reinicios = partes[0], int(partes[1])
                if reinicios_iniciais is None:
                    reinicios_iniciais = reinicios
                elif reinicios > reinicios_iniciais:
                    return False, "app reiniciou"
                if status == "running" and "preço coletado" in _docker(
                        repo, executar, [*COMPOSE, "logs", "--since", desde, "app"]):
                    return True, ""
    return False, f"sem 'preço coletado' em {espera_s} s (status: {status})"


def criar_enviar(env: Mapping[str, str], api_base: str = "https://api.telegram.org") -> Callable[[str], bool]:
    """Avisos só pelo bot de ops. Nunca lê TELEGRAM_BOT_TOKEN: esse é o do canal público."""
    token, chat = env.get("OPS_TELEGRAM_BOT_TOKEN"), env.get("OPS_TELEGRAM_CHAT_ID")
    if not token or not chat:
        def sem_ops(_texto: str) -> bool:
            log.warning("sem OPS_TELEGRAM_*: aviso não enviado")
            return False
        return sem_ops
    return lambda texto: enviar_telegram(token, chat, texto, api_base=api_base)


# ---------- a rodada ----------

@dataclass
class Dependencias:
    executar: Callable[..., subprocess.CompletedProcess]
    buscar_check_runs: Callable[[str], list[dict]]
    enviar: Callable[[str], bool]
    dormir: Callable[[float], None]
    agora: Callable[[], datetime]


def _data(texto: str) -> datetime:
    return datetime.fromisoformat(texto)


def _avisar(deps: Dependencias, texto: str) -> None:
    if not deps.enviar(texto):
        log.warning("aviso não chegou ao Telegram de ops")


def anotar_problema(estado: dict, tipo: str, agora: datetime, enviar: Callable[[str], bool]) -> None:
    """Falha que impede as rodadas (git, GitHub, bug): avisa uma vez se durar 1 hora."""
    problema = estado.get("problema")
    if not problema or problema.get("tipo") != tipo:
        estado["problema"] = {"tipo": tipo, "desde": agora.isoformat(), "avisado": False}
        return
    duracao = agora - _data(problema["desde"])
    if duracao >= PROBLEMA_PERSISTENTE and not problema.get("avisado"):
        problema["avisado"] = True
        if not enviar(mensagem_problema(tipo, int(duracao.total_seconds() // 60))):
            log.warning("aviso não chegou ao Telegram de ops")


def limpar_problema(estado: dict, enviar: Callable[[str], bool]) -> bool:
    """Tira o problema anotado; avisa que voltou só se tinha avisado que parou. True se mudou o estado."""
    problema = estado.pop("problema", None)
    if problema and problema.get("avisado") and not enviar(mensagem_problema_resolvido(problema["tipo"])):
        log.warning("aviso não chegou ao Telegram de ops")
    return problema is not None


def rodada(repo: Path, caminho_estado: Path, saida_deploy: Path, deps: Dependencias) -> str:
    """Uma verificação: sobe o topo da main se ele for novo e tiver os 4 checks verdes."""
    estado = carregar_estado(caminho_estado)
    try:
        alvo = sha_remoto(repo, deps.executar)
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired, OSError) as erro:
        log.warning("git indisponível: %s", type(erro).__name__)
        anotar_problema(estado, "git fetch falhando", deps.agora(), deps.enviar)
        salvar_estado(caminho_estado, estado)
        return "git_indisponivel"

    if alvo == estado["no_ar"]:
        if limpar_problema(estado, deps.enviar):
            salvar_estado(caminho_estado, estado)
        return "nada_novo"
    agora = deps.agora()
    reg = estado["commits"].get(alvo) or {"visto_em": agora.isoformat(), "tentativas": 0}
    if reg.get("resultado") in ("falhou", "superado"):
        if limpar_problema(estado, deps.enviar):
            salvar_estado(caminho_estado, estado)
        return "ignorado"
    if (reg.get("resultado") == "ci_vermelho"
            and agora - _data(reg.get("verificado_em", reg["visto_em"])) < RECONSULTA_VERMELHO):
        return "ignorado"

    try:
        runs = deps.buscar_check_runs(alvo)
    except GithubIndisponivel as erro:
        log.warning("%s", erro)
        anotar_problema(estado, "API do GitHub indisponível", agora, deps.enviar)
        salvar_estado(caminho_estado, estado)
        return "github_indisponivel"
    limpar_problema(estado, deps.enviar)
    estado["commits"][alvo] = reg
    reg["verificado_em"] = agora.isoformat()

    def titulo() -> str:
        try:
            return titulo_commit(repo, alvo, deps.executar)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired, OSError):
            return "(sem título)"

    situacao, nomes = avaliar_ci(runs)
    if situacao == "pendente":
        if reg.get("resultado") == "ci_vermelho":
            # alguém rodou o CI de novo: a espera conta a partir de agora, não de quando o commit apareceu
            del reg["resultado"]
            reg["visto_em"] = agora.isoformat()
            reg.pop("avisou_incompleto", None)
        espera = agora - _data(reg["visto_em"])
        if espera >= AVISO_CI_INCOMPLETO and not reg.get("avisou_incompleto"):
            reg["avisou_incompleto"] = True
            _avisar(deps, mensagem_ci_incompleto(alvo, titulo(), int(espera.total_seconds() // 60)))
        salvar_estado(caminho_estado, estado)
        return "aguardando_ci"
    if situacao == "vermelho":
        if reg.get("resultado") != "ci_vermelho":
            reg["resultado"] = "ci_vermelho"
            _avisar(deps, mensagem_ci_vermelho(alvo, titulo(), nomes))
        salvar_estado(caminho_estado, estado)
        return "ci_vermelho"

    if reg.get("tentativas", 0) >= MAX_TENTATIVAS:
        reg["resultado"] = "falhou"
        salvar_estado(caminho_estado, estado)
        _avisar(deps, mensagem_falha(alvo, titulo(), "interrompido",
                                     f"o deploy foi interrompido {reg['tentativas']} vezes "
                                     "(VM reiniciou ou o processo morreu). Rode ./scripts/deploy.sh à mão."))
        return "falhou"

    # grava antes de rodar: se a VM cair no meio, a próxima rodada sabe que foi interrompido
    reg["tentativas"] = reg.get("tentativas", 0) + 1
    reg["resultado"] = "deployando"
    salvar_estado(caminho_estado, estado)
    log.info("subindo %s", alvo[:7])
    inicio = deps.agora()

    resultado_deploy = rodar_deploy(repo, alvo, saida_deploy, deps.executar)
    if resultado_deploy == "superado":
        # um deploy manual já levou a VM além deste commit: a próxima rodada cuida do topo da main
        reg["resultado"] = "superado"
        salvar_estado(caminho_estado, estado)
        return "superado"
    if resultado_deploy != "ok":
        reg["resultado"] = "falhou"
        salvar_estado(caminho_estado, estado)
        etapa = "tempo esgotado" if resultado_deploy == "tempo_esgotado" else "deploy.sh"
        _avisar(deps, mensagem_falha(alvo, titulo(), etapa, ultimas_linhas(saida_deploy)))
        return "falhou"

    ok, motivo = app_saudavel(repo, inicio, deps.executar, deps.dormir)
    if not ok:
        reg["resultado"] = "falhou"
        salvar_estado(caminho_estado, estado)
        _avisar(deps, mensagem_falha(alvo, titulo(), "saúde", f"{motivo}\n\n{ultimas_linhas(saida_deploy)}"))
        return "falhou"

    reg["resultado"] = "no_ar"
    estado["no_ar"] = alvo
    salvar_estado(caminho_estado, estado)
    _avisar(deps, mensagem_sucesso(alvo, titulo(), (deps.agora() - inicio).total_seconds()))
    return "no_ar"


def principal(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Sobe a main na VM quando o CI do commit está verde.")
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument("--estado", type=Path,
                        default=Path.home() / ".local" / "state" / "btc-monitor" / "deploy.json")
    args = parser.parse_args(argv)

    deps = Dependencias(executar=subprocess.run, buscar_check_runs=buscar_check_runs,
                        enviar=criar_enviar(os.environ), dormir=time.sleep,
                        agora=lambda: datetime.now(timezone.utc))
    try:
        resultado = rodada(args.repo, args.estado, args.estado.parent / "deploy-saida.log", deps)
    except Exception as erro:  # noqa: BLE001 — o timer roda de novo em 2 min; o journal guarda o traceback
        log.exception("erro inesperado na rodada")
        try:  # um bug que se repete a cada rodada também precisa chegar ao ops
            estado = carregar_estado(args.estado)
            anotar_problema(estado, f"erro inesperado ({type(erro).__name__})", deps.agora(), deps.enviar)
            salvar_estado(args.estado, estado)
        except Exception:  # noqa: BLE001
            log.exception("não deu para anotar o problema no estado")
        return 1
    if resultado != "nada_novo":  # o "nada novo" a cada 2 min só encheria o journal
        log.info("rodada: %s", resultado)
    return 0


if __name__ == "__main__":
    # stderr vai para o journald (journalctl -u btc-monitor-deploy)
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    sys.exit(principal())
