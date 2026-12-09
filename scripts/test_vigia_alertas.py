"""Testes do vigia de alertas. Rodar: python -m unittest discover -s scripts -p "test_*.py" -v

Nenhum teste fala com o Grafana ou o Telegram reais.
"""

import json
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path

from vigia_alertas import (
    Disparo,
    Resultado,
    carregar_estado,
    disparos_ativos,
    escolher_novo,
    ler_resultado,
    montar_mensagem,
    nome_branch,
    salvar_estado,
)

ALERTA = {
    "fingerprint": "bd928579bb9038a7",
    "startsAt": "2026-12-09T02:56:20.000Z",
    "status": {"state": "active", "silencedBy": [], "inhibitedBy": []},
    "labels": {"__alert_rule_uid__": "coleta-parada", "alertname": "Coleta parada"},
    "annotations": {"summary": "Nenhuma coleta com sucesso na Binance nos últimos 5 minutos."},
}


def alerta(fingerprint="bd928579bb9038a7", inicio="2026-12-09T02:56:20.000Z", uid="coleta-parada"):
    return {**ALERTA, "fingerprint": fingerprint, "startsAt": inicio,
            "labels": {**ALERTA["labels"], "__alert_rule_uid__": uid}}


def saida_claude(texto, is_error=False):
    return json.dumps({"type": "result", "is_error": is_error, "result": texto})


class NucleoTest(unittest.TestCase):
    def test_disparos_ativos_monta_chave_e_campos(self):
        [d] = disparos_ativos([ALERTA, {**ALERTA, "status": {"state": "suppressed"}}])
        self.assertEqual(d.chave, "bd928579bb9038a7@2026-12-09T02:56:20.000Z")
        self.assertEqual((d.regra_uid, d.titulo), ("coleta-parada", "Coleta parada"))
        self.assertEqual(d.inicio, datetime(2026, 12, 9, 2, 56, 20, tzinfo=timezone.utc))
        self.assertEqual(d.resumo, ALERTA["annotations"]["summary"])
        self.assertEqual(d.bruto, ALERTA)

    def test_escolher_novo_ignora_tratado(self):
        antigo, novo = disparos_ativos([
            alerta("aaa", "2026-12-09T01:00:00.000Z"),
            alerta("bbb", "2026-12-09T02:00:00.000Z", "telegram-falhando"),
        ])
        self.assertEqual(escolher_novo([novo, antigo], set()), antigo)
        self.assertEqual(escolher_novo([novo, antigo], {antigo.chave}), novo)
        self.assertIsNone(escolher_novo([novo, antigo], {antigo.chave, novo.chave}))

    def test_escolher_novo_regra_que_voltou(self):
        [primeiro] = disparos_ativos([alerta(inicio="2026-12-09T01:00:00.000Z")])
        [voltou] = disparos_ativos([alerta(inicio="2026-12-09T03:00:00.000Z")])
        self.assertEqual(escolher_novo([voltou], {primeiro.chave}), voltou)

    def test_estado_ida_e_volta_e_limite_200(self):
        with tempfile.TemporaryDirectory() as tmp:
            caminho = Path(tmp) / "estado.json"
            self.assertEqual(carregar_estado(caminho), set())
            for i in range(250):  # como o principal faz: carrega, marca uma, salva
                tratados = carregar_estado(caminho)
                tratados.add(f"k{i:03d}")
                salvar_estado(caminho, tratados)
            carregado = carregar_estado(caminho)
            self.assertEqual(len(carregado), 200)
            self.assertIn("k249", carregado)
            self.assertNotIn("k000", carregado)

    def test_estado_corrompido_vira_vazio(self):
        with tempfile.TemporaryDirectory() as tmp:
            caminho = Path(tmp) / "estado.json"
            caminho.write_text("{", encoding="utf-8")
            self.assertEqual(carregar_estado(caminho), set())
            self.assertTrue((Path(tmp) / "estado.json.corrompido").exists())

    def test_nome_branch_em_brasilia(self):
        [d] = disparos_ativos([ALERTA])
        self.assertEqual(nome_branch(d, datetime(2026, 12, 9, 2, 56, tzinfo=timezone.utc)),
                         "fix/alerta-coleta-parada-20261208-2356")

    def test_ler_resultado_pr(self):
        texto = ('Investiguei.\n```json\n{"acao": "pr", "causa": "x", '
                 '"pr": "https://github.com/a/b/pull/9", "proximo_passo": "revisar"}\n```')
        self.assertEqual(ler_resultado(saida_claude(texto), "C:/x.log"),
                         Resultado("pr", "x", "https://github.com/a/b/pull/9", "revisar"))

    def test_ler_resultado_pega_o_ultimo_objeto(self):
        texto = ('rascunho {"acao": "pr", "causa": "a", "pr": null, "proximo_passo": "b"}\n'
                 'final {"acao": "sem_pr", "causa": "app desligado", "pr": null, "proximo_passo": "subir o app"}')
        r = ler_resultado(saida_claude(texto), "C:/x.log")
        self.assertEqual((r.acao, r.causa, r.pr), ("sem_pr", "app desligado", None))

    def test_ler_resultado_saida_quebrada(self):
        valido = '{"acao": "sem_pr", "causa": "c", "pr": null, "proximo_passo": "p"}'
        for saida in ["", "não é json", saida_claude(valido, is_error=True), saida_claude("nada aqui"),
                      saida_claude('{"acao": "outra", "causa": "c", "pr": null, "proximo_passo": "p"}')]:
            with self.subTest(saida=saida):
                r = ler_resultado(saida, "C:/x.log")
                self.assertEqual(r.acao, "falha")
                self.assertIn("Veja o log: C:/x.log", r.proximo_passo)

    def test_mensagem_preserva_acentos(self):
        [d] = disparos_ativos([ALERTA])
        msg = montar_mensagem(d, "dev", Resultado("sem_pr", "App desligado.", None, "Suba o app."))
        self.assertIn("🔎 Coleta parada (dev) — desde 08/12 23:56 (Brasília)", msg)
        self.assertIn("últimos", msg)
        self.assertIn("Causa: App desligado.", msg)
        self.assertIn("Sem PR. Próximo passo: Suba o app.", msg)

    def test_mensagem_linha_final_por_acao(self):
        [d] = disparos_ativos([ALERTA])
        casos = {"pr": "PR aberto: https://u", "pr_existente": "Já existe PR: https://u",
                 "falha": "⚠️ Investigação falhou. p"}
        for acao, esperado in casos.items():
            with self.subTest(acao=acao):
                self.assertIn(esperado, montar_mensagem(d, "prd", Resultado(acao, "c", "https://u", "p")))

    def test_mensagem_corta_em_4000(self):
        [d] = disparos_ativos([ALERTA])
        msg = montar_mensagem(d, "dev", Resultado("sem_pr", "x" * 10_000, None, "p"))
        self.assertLessEqual(len(msg), 4000)


if __name__ == "__main__":
    unittest.main()
