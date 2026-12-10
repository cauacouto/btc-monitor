"""Deploy automático: a VM sobe sozinha cada commit novo da main com os 4 checks do CI verdes.

Roda a cada 2 minutos por um timer systemd na VM (scripts/instalar-deploy-automatico.sh), sob
`doppler run`. Avisa o resultado só no bot de ops (OPS_TELEGRAM_*). O GitHub não tem nenhum
acesso à VM: é ela que pergunta. Só biblioteca padrão.
Desenho: docs/superpowers/specs/2026-12-10-deploy-automatico-design.md
"""

from __future__ import annotations

import json
import logging
import os
import subprocess
import urllib.error
import urllib.request
from collections.abc import Callable, Mapping
from datetime import datetime, timezone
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


def carregar_estado(caminho: Path) -> dict:
    try:
        estado = json.loads(caminho.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return _estado_vazio()
    if (not isinstance(estado, dict) or not isinstance(estado.get("commits"), dict)
            or not (estado.get("no_ar") is None or isinstance(estado.get("no_ar"), str))):
        return _estado_vazio()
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


def mensagem_falha(sha: str, titulo: str, etapa: str, saida: str) -> str:
    cabecalho = (f"❌ deploy {_curto(sha)} falhou ({etapa})\n{titulo}\n"
                 "A versão anterior continua valendo até o próximo merge ou deploy manual.\n\n")
    espaco = LIMITE_MENSAGEM - len(cabecalho)
    return cabecalho + saida[-espaco:] if espaco > 0 else _cortar(cabecalho)


def mensagem_ci_vermelho(sha: str, titulo: str, checks: list[str]) -> str:
    return _cortar(f"⛔ {_curto(sha)} não sobe: CI vermelho\n{titulo}\nfalharam: {', '.join(checks)}")


def mensagem_ci_incompleto(sha: str, titulo: str, minutos: int) -> str:
    return _cortar(f"⏳ {_curto(sha)} sem CI completo há {minutos} min\n{titulo}\n"
                   "Confira o Actions: algum check não rodou ou mudou de nome.")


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


def rodar_deploy(repo: Path, sha: str, saida: Path, executar, timeout_s: int = 2400) -> bool:
    saida.parent.mkdir(parents=True, exist_ok=True)
    with saida.open("w", encoding="utf-8") as arquivo:
        try:
            r = executar(["./scripts/deploy.sh", sha], cwd=repo, stdout=arquivo, stderr=subprocess.STDOUT,
                         text=True, timeout=timeout_s)
        except subprocess.TimeoutExpired:
            arquivo.write(f"\ndeploy.sh passou de {timeout_s} s e foi interrompido\n")
            return False
    return r.returncode == 0


def ultimas_linhas(caminho: Path, n: int = 20) -> str:
    try:
        linhas = caminho.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return ""
    return "\n".join(linhas[-n:])


def _docker(repo: Path, executar, cmd: list[str]) -> str:
    r = executar(cmd, cwd=repo, capture_output=True, text=True, timeout=60)
    return r.stdout if r.returncode == 0 else ""


def app_saudavel(repo: Path, inicio: datetime, executar, dormir: Callable[[float], None],
                 espera_s: int = 180, intervalo_s: int = 10) -> tuple[bool, str]:
    """Contêiner app rodando, sem reiniciar e com "preço coletado" no log desde o início do deploy.

    Não exige contêiner novo: num commit só de docs o compose não recria a app.
    """
    desde = inicio.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    reinicios_iniciais = None
    status = "desconhecido"
    for _ in range(espera_s // intervalo_s):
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
        dormir(intervalo_s)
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
