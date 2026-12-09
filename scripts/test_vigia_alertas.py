"""Testes do vigia de alertas. Rodar: python -m unittest discover -s scripts -p "test_*.py" -v

Nenhum teste fala com o Grafana ou o Telegram reais.
"""

import json
import logging
import os
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from datetime import datetime, timezone
from unittest import mock
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs

from vigia_alertas import (
    GrafanaIndisponivel,
    Resultado,
    adquirir_trava,
    ambiente_do_agente,
    buscar_alertas,
    carregar_estado,
    comando_agente,
    enviar_telegram,
    liberar_trava,
    montar_prompt,
    preparar_worktree,
    principal,
    remover_worktree,
    rodar_agente,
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

    def test_ler_resultado_com_chaves_na_causa(self):
        texto = ('Consulta: rate(btc_coletas_total{resultado="sucesso"}[5m])\n'
                 '{"acao": "pr", "causa": "regex {service_name=\\"bc-monitor\\"} errada", '
                 '"pr": "https://github.com/a/b/pull/9", "proximo_passo": "revisar"}')
        r = ler_resultado(saida_claude(texto), "C:/x.log")
        self.assertEqual((r.acao, r.pr), ("pr", "https://github.com/a/b/pull/9"))
        self.assertIn('{service_name="bc-monitor"}', r.causa)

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


class ServidorFalso:
    """HTTP local que responde o status/corpo configurados e guarda a última requisição."""

    def __init__(self, status=200, corpo=b"[]"):
        self.status, self.corpo, self.ultima = status, corpo, None
        dono = self

        class Handler(BaseHTTPRequestHandler):
            def _responder(self):
                tamanho = int(self.headers.get("Content-Length") or 0)
                dono.ultima = {"caminho": self.path, "cabecalhos": dict(self.headers),
                               "corpo": self.rfile.read(tamanho).decode("utf-8")}
                self.send_response(dono.status)
                self.end_headers()
                self.wfile.write(dono.corpo)

            do_GET = do_POST = _responder

            def log_message(self, *args):
                pass

        self.servidor = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.servidor.server_address[1]}"
        threading.Thread(target=self.servidor.serve_forever, daemon=True).start()

    def desligar(self):
        self.servidor.shutdown()
        self.servidor.server_close()

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.desligar()


def url_porta_fechada():
    s = ServidorFalso()
    s.desligar()
    return s.url


def git(*args, cwd):
    return subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True, text=True).stdout


class IntegracoesTest(unittest.TestCase):
    def test_buscar_alertas_decodifica_utf8(self):
        with ServidorFalso(corpo=json.dumps([ALERTA], ensure_ascii=False).encode("utf-8")) as s:
            [a] = buscar_alertas(s.url, "admin", "segredo")
        self.assertIn("últimos", a["annotations"]["summary"])
        self.assertTrue(s.ultima["cabecalhos"]["Authorization"].startswith("Basic "))
        self.assertIn("active=true&silenced=false&inhibited=false", s.ultima["caminho"])

    def test_buscar_alertas_erros_viram_indisponivel(self):
        for status, corpo in [(401, b"{}"), (502, b"erro"), (200, b"<html>")]:
            with self.subTest(status=status), ServidorFalso(status, corpo) as s:
                with self.assertRaises(GrafanaIndisponivel) as erro:
                    buscar_alertas(s.url, "admin", "segredo")
                self.assertNotIn("segredo", str(erro.exception))
        with self.assertRaises(GrafanaIndisponivel):
            buscar_alertas(url_porta_fechada(), "admin", "segredo", timeout=2)

    def test_enviar_telegram_ok(self):
        with ServidorFalso(200, b'{"ok": true}') as s:
            self.assertTrue(enviar_telegram("TOKEN-FALSO", "-100", "últimos", api_base=s.url))
        self.assertEqual(s.ultima["caminho"], "/botTOKEN-FALSO/sendMessage")
        corpo = parse_qs(s.ultima["corpo"])
        self.assertEqual((corpo["chat_id"], corpo["text"]), (["-100"], ["últimos"]))

    def test_enviar_telegram_falha_nao_loga_token(self):
        with self.assertLogs("vigia", level="WARNING") as logs:
            with ServidorFalso(400, b'{"ok": false}') as s:
                self.assertFalse(enviar_telegram("TOKEN-FALSO", "-100", "x", api_base=s.url))
            self.assertFalse(enviar_telegram("TOKEN-FALSO", "-100", "x", api_base=url_porta_fechada(), timeout=2))
        self.assertEqual(len(logs.output), 2)
        self.assertIn("HTTP 400", logs.output[0])
        for linha in logs.output:
            self.assertNotIn("TOKEN-FALSO", linha)

    def test_enviar_telegram_token_com_quebra_de_linha_nao_levanta(self):
        with self.assertLogs("vigia", level="WARNING") as logs:
            with ServidorFalso(200, b'{"ok": true}') as s:
                self.assertFalse(enviar_telegram("TOKEN-FALSO\n", "-100", "x", api_base=s.url))
        self.assertNotIn("TOKEN-FALSO", "\n".join(logs.output))

    def test_trava_exclusiva(self):
        with tempfile.TemporaryDirectory() as tmp:
            trava = Path(tmp) / "vigia.lock"
            self.assertTrue(adquirir_trava(trava, 1000.0))
            self.assertFalse(adquirir_trava(trava, 1001.0))
            liberar_trava(trava)
            self.assertTrue(adquirir_trava(trava, 1002.0))

    def test_trava_velha_e_reassumida(self):
        with tempfile.TemporaryDirectory() as tmp:
            trava = Path(tmp) / "vigia.lock"
            self.assertTrue(adquirir_trava(trava, 0.0))
            self.assertFalse(adquirir_trava(trava, 2399.0))
            self.assertTrue(adquirir_trava(trava, 2401.0))
            self.assertFalse(adquirir_trava(trava, 2402.0))

    def test_ambiente_do_agente_remove_segredos(self):
        env = {n: "x" for n in ["OPS_TELEGRAM_BOT_TOKEN", "TELEGRAM_BOT_TOKEN", "GROQ_API_KEY", "DB_PASSWORD",
                                "DB_USER", "GRAFANA_ADMIN_PASSWORD", "GRAFANA_SENHA", "GRAFANA_TOKEN", "PATH"]}
        self.assertEqual(set(ambiente_do_agente(env)), {"GRAFANA_TOKEN", "PATH"})

    def test_comando_agente_proibe_merge_e_push_na_main(self):
        cmd = comando_agente("claude", "fix/alerta-x-20261209-0000")
        self.assertEqual(cmd[:2], ["claude", "-p"])
        proibidos = cmd[cmd.index("--disallowedTools") + 1]
        self.assertIn("Bash(gh pr merge:*)", proibidos)
        permitidos = cmd[cmd.index("--allowedTools") + 1].split(",")
        self.assertNotIn("Bash(git:*)", permitidos)
        self.assertIn("Bash(git push -u origin fix/alerta-x-20261209-0000)", permitidos)
        self.assertEqual([p for p in permitidos if p.startswith("Bash(git push")],
                         ["Bash(git push -u origin fix/alerta-x-20261209-0000)"])
        self.assertFalse(any("merge" in p for p in permitidos))

    def test_rodar_agente_devolve_stdout_e_grava_log(self):
        with tempfile.TemporaryDirectory() as tmp:
            caminho_log = Path(tmp) / "logs" / "d.log"
            cmd = [sys.executable, "-c", "import sys; d = sys.stdin.read(); print('saída:' + d); print('aviso', file=sys.stderr)"]
            env = {**os.environ, "PYTHONIOENCODING": "utf-8"}  # o Python falso; o claude já usa UTF-8
            saida = rodar_agente(cmd, "prompt ç", Path(tmp), env, caminho_log)
            self.assertEqual(saida.strip(), "saída:prompt ç")
            self.assertIn("aviso", caminho_log.read_text(encoding="utf-8"))

    def test_rodar_agente_timeout_devolve_vazio(self):
        with tempfile.TemporaryDirectory() as tmp:
            caminho_log = Path(tmp) / "d.log"
            cmd = [sys.executable, "-c", "import time; time.sleep(5)"]
            self.assertEqual(rodar_agente(cmd, "", Path(tmp), dict(os.environ), caminho_log, timeout_s=1), "")
            self.assertIn("tempo esgotado", caminho_log.read_text(encoding="utf-8"))

    def test_rodar_agente_timeout_mata_os_netos(self):
        # O filho cria um neto que herda a saída e dorme 20 s; o timeout tem de matar a árvore toda.
        neto = "import time; time.sleep(20)"
        filho = f"import subprocess, sys, time; subprocess.Popen([sys.executable, '-c', {neto!r}]); time.sleep(20)"
        with tempfile.TemporaryDirectory() as tmp:
            inicio = time.monotonic()
            saida = rodar_agente([sys.executable, "-c", filho], "", Path(tmp), dict(os.environ),
                                 Path(tmp) / "d.log", timeout_s=2)
            self.assertEqual(saida, "")
            self.assertLess(time.monotonic() - inicio, 10)

    def test_rodar_agente_timeout_guarda_saida_parcial(self):
        cmd = [sys.executable, "-c", "import sys, time; print('pista', flush=True); time.sleep(20)"]
        with tempfile.TemporaryDirectory() as tmp:
            caminho_log = Path(tmp) / "d.log"
            rodar_agente(cmd, "", Path(tmp), dict(os.environ), caminho_log, timeout_s=2)
            self.assertIn("pista", caminho_log.read_text(encoding="utf-8"))

    def test_worktree_ida_e_volta(self):
        with tempfile.TemporaryDirectory() as tmp:
            origem, repo = Path(tmp) / "origem", Path(tmp) / "repo"
            origem.mkdir()
            git("init", "-q", "-b", "main", cwd=origem)
            (origem / "a.txt").write_text("a")
            git("add", ".", cwd=origem)
            git("-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "a", cwd=origem)
            git("clone", "-q", str(origem), str(repo), cwd=tmp)
            destino = Path(tmp) / "trabalho" / "fix_alerta-x"
            preparar_worktree(repo, destino, "fix/alerta-x")
            self.assertTrue((destino / "a.txt").exists())
            self.assertEqual(git("branch", "--show-current", cwd=destino).strip(), "fix/alerta-x")
            remover_worktree(repo, destino, "fix/alerta-x", apagar_branch=True)
            self.assertFalse(destino.exists())
            self.assertEqual(git("branch", "--list", "fix/alerta-x", cwd=repo).strip(), "")


SAIDA_PR = saida_claude('{"acao": "pr", "causa": "regex errada", "pr": "https://github.com/a/b/pull/9", '
                        '"proximo_passo": "revisar"}')


class PrincipalTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)
        self.env = {"VIGIA_DIR": str(self.dir), "OPS_TELEGRAM_BOT_TOKEN": "TOKEN-FALSO",
                    "OPS_TELEGRAM_CHAT_ID": "-100", "PATH": os.environ.get("PATH", "")}
        self.mocks = {}
        padroes = {"buscar_alertas": [ALERTA], "preparar_worktree": None, "remover_worktree": None,
                   "rodar_agente": SAIDA_PR, "enviar_telegram": True}
        for nome, retorno in padroes.items():
            p = mock.patch(f"vigia_alertas.{nome}", return_value=retorno)
            self.mocks[nome] = p.start()
            self.addCleanup(p.stop)
        p = mock.patch("vigia_alertas.shutil.which", return_value="claude")
        p.start()
        self.addCleanup(p.stop)
        self.addCleanup(lambda: logging.getLogger("vigia").handlers.clear())

    def rodar(self, *argv):
        return principal(list(argv), self.env, lambda: datetime(2026, 12, 9, 3, 0, tzinfo=timezone.utc))

    def test_montar_prompt_troca_marcadores(self):
        [d] = disparos_ativos([ALERTA])
        p = montar_prompt("{{AMBIENTE}} {{GRAFANA_URL}} {{BRANCH}} {{REGRA_UID}}\n{{ALERTA_JSON}}", d, "dev",
                          "http://127.0.0.1:3000", "fix/alerta-coleta-parada-x")
        self.assertNotIn("{{", p)
        self.assertTrue(p.startswith("dev http://127.0.0.1:3000 fix/alerta-coleta-parada-x coleta-parada\n"))
        self.assertIn('"fingerprint": "bd928579bb9038a7"', p)
        self.assertIn("últimos", p)

    def test_prompt_tem_regras_obrigatorias(self):
        texto = (Path(__file__).parent / "vigia-alertas.prompt.md").read_text(encoding="utf-8")
        for trecho in ["gh pr merge", "main", "pr_existente", "sem_pr", "noreply", "{{ALERTA_JSON}}",
                       "{{BRANCH}}", "{{REGRA_UID}}", "{{GRAFANA_URL}}", "{{AMBIENTE}}"]:
            self.assertIn(trecho, texto)

    def test_principal_sem_telegram_devolve_2(self):
        del self.env["OPS_TELEGRAM_CHAT_ID"]
        self.assertEqual(self.rodar(), 2)
        self.mocks["buscar_alertas"].assert_not_called()

    def test_principal_prd_sem_senha_devolve_2(self):
        self.assertEqual(self.rodar("--ambiente", "prd"), 2)
        self.mocks["buscar_alertas"].assert_not_called()

    def test_principal_grafana_fora_nao_envia_nem_marca(self):
        self.mocks["buscar_alertas"].side_effect = GrafanaIndisponivel("fora")
        self.assertEqual(self.rodar(), 0)
        self.mocks["enviar_telegram"].assert_not_called()
        self.assertFalse((self.dir / "estado.json").exists())

    def test_principal_trata_um_disparo_e_marca(self):
        self.assertEqual(self.rodar(), 0)
        self.mocks["buscar_alertas"].assert_called_once_with("http://127.0.0.1:3000", "admin", "admin")
        token, chat, texto = self.mocks["enviar_telegram"].call_args.args
        self.assertEqual((token, chat), ("TOKEN-FALSO", "-100"))
        self.assertIn("PR aberto: https://github.com/a/b/pull/9", texto)
        self.assertIn("bd928579bb9038a7@2026-12-09T02:56:20.000Z", carregar_estado(self.dir / "estado.json"))
        self.assertFalse(self.mocks["remover_worktree"].call_args.kwargs["apagar_branch"])
        cmd, prompt, cwd, env_agente, caminho_log = self.mocks["rodar_agente"].call_args.args
        self.assertNotIn("OPS_TELEGRAM_BOT_TOKEN", env_agente)
        self.assertEqual(env_agente["VIGIA_AMBIENTE"], "dev")
        self.assertIn("fix/alerta-coleta-parada-20261209-0000", prompt)
        self.assertFalse((self.dir / "vigia.lock").exists())

        self.assertEqual(self.rodar(), 0)
        self.mocks["rodar_agente"].assert_called_once()

    def test_principal_agente_falha_envia_e_marca(self):
        self.mocks["rodar_agente"].return_value = ""
        self.assertEqual(self.rodar(), 0)
        self.assertIn("Investigação falhou", self.mocks["enviar_telegram"].call_args.args[2])
        self.assertEqual(len(carregar_estado(self.dir / "estado.json")), 1)
        self.assertTrue(self.mocks["remover_worktree"].call_args.kwargs["apagar_branch"])

    def test_principal_erro_inesperado_avisa_marca_e_devolve_1(self):
        self.mocks["preparar_worktree"].side_effect = subprocess.CalledProcessError(128, "git")
        self.assertEqual(self.rodar(), 1)
        self.assertIn("Erro no vigia: CalledProcessError", self.mocks["enviar_telegram"].call_args.args[2])
        self.assertEqual(len(carregar_estado(self.dir / "estado.json")), 1)
        self.assertFalse((self.dir / "vigia.lock").exists())

    def test_principal_trava_ocupada_nao_roda(self):
        (self.dir / "vigia.lock").write_text(str(time.time()), encoding="utf-8")
        self.assertEqual(self.rodar(), 0)
        self.mocks["rodar_agente"].assert_not_called()

    def test_principal_agente_nao_recebe_senha_admin(self):
        self.env["GRAFANA_ADMIN_PASSWORD"] = "senha-prd"
        self.env["GRAFANA_VIGIA_TOKEN"] = "glsa_viewer"
        self.assertEqual(self.rodar("--ambiente", "prd"), 0)
        env_agente = self.mocks["rodar_agente"].call_args.args[3]
        self.assertNotIn("senha-prd", env_agente.values())
        self.assertNotIn("GRAFANA_SENHA", env_agente)
        self.assertEqual(env_agente["GRAFANA_TOKEN"], "glsa_viewer")

    def test_principal_dev_agente_sem_credencial(self):
        self.assertEqual(self.rodar(), 0)
        env_agente = self.mocks["rodar_agente"].call_args.args[3]
        self.assertNotIn("GRAFANA_SENHA", env_agente)
        self.assertEqual(env_agente.get("GRAFANA_TOKEN", ""), "")

    def test_principal_prd_padrao_porta_do_tunel_3001(self):
        self.env["GRAFANA_ADMIN_PASSWORD"] = "senha-prd"
        self.rodar("--ambiente", "prd")
        self.assertEqual(self.mocks["buscar_alertas"].call_args.args[0], "http://127.0.0.1:3001")

    def test_principal_prd_usa_senha_do_doppler(self):
        self.env["GRAFANA_ADMIN_PASSWORD"] = "senha-prd"
        self.env["GRAFANA_URL"] = "http://127.0.0.1:3001"
        self.assertEqual(self.rodar("--ambiente", "prd"), 0)
        self.mocks["buscar_alertas"].assert_called_once_with("http://127.0.0.1:3001", "admin", "senha-prd")
        self.assertIn("(prd)", self.mocks["enviar_telegram"].call_args.args[2])


if __name__ == "__main__":
    unittest.main()
