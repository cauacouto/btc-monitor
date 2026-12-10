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
from pathlib import Path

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
