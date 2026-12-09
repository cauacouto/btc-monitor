"""Vigia de alertas: pega alertas novos do Grafana, chama o Claude Code para investigar
(e abrir PR quando a causa é código) e manda o diagnóstico no bot de dev.

Roda a cada 5 minutos pelo Agendador do Windows (scripts/instalar-vigia.ps1), sob `doppler run`.
Só biblioteca padrão. Desenho: docs/superpowers/specs/2026-12-09-vigia-alertas-design.md
"""

from __future__ import annotations

import json
import logging
import os
import re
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
