"""Testes do deploy automático. Rodar: python -m unittest discover -s scripts -p "test_*.py" -v

Nenhum teste fala com GitHub, Telegram ou Docker reais.
"""

import json
import subprocess
import tempfile
import threading
import unittest
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from deploy_automatico import (
    CHECKS_EXIGIDOS,
    LIMITE_COMMITS,
    GithubIndisponivel,
    app_saudavel,
    avaliar_ci,
    buscar_check_runs,
    carregar_estado,
    criar_enviar,
    mensagem_ci_incompleto,
    mensagem_ci_vermelho,
    mensagem_falha,
    mensagem_sucesso,
    rodar_deploy,
    salvar_estado,
    sha_remoto,
    titulo_commit,
    ultimas_linhas,
)

SHA = "0123456789abcdef0123456789abcdef01234567"


def run(nome, conclusao="success", status="completed", id_=1):
    return {"id": id_, "name": nome, "status": status, "conclusion": conclusao if status == "completed" else None}


def todos_verdes():
    return [run(nome, id_=i) for i, nome in enumerate(CHECKS_EXIGIDOS, start=1)]


class NucleoTest(unittest.TestCase):
    def test_checks_exigidos_sao_os_4_do_ci(self):
        self.assertEqual(CHECKS_EXIGIDOS, ("Lint (Checkstyle)", "Testes unitários e cobertura",
                                           "Integração (Postgres + Kafka)", "Segurança (Trivy)"))

    def test_ci_verde_com_os_4_checks_success(self):
        self.assertEqual(avaliar_ci(todos_verdes()), ("verde", []))

    def test_ci_pendente_quando_falta_um_check(self):
        self.assertEqual(avaliar_ci(todos_verdes()[:3]), ("pendente", ["Segurança (Trivy)"]))

    def test_ci_pendente_quando_um_esta_rodando(self):
        runs = todos_verdes()
        runs[0] = run("Lint (Checkstyle)", status="in_progress", id_=1)
        self.assertEqual(avaliar_ci(runs), ("pendente", ["Lint (Checkstyle)"]))

    def test_ci_vermelho_com_failure_cancelled_ou_skipped(self):
        for conclusao in ("failure", "cancelled", "skipped", "timed_out", "neutral"):
            with self.subTest(conclusao=conclusao):
                runs = todos_verdes()
                runs[1] = run("Testes unitários e cobertura", conclusao, id_=2)
                self.assertEqual(avaliar_ci(runs), ("vermelho", ["Testes unitários e cobertura"]))

    def test_ci_vermelho_prevalece_sobre_pendente(self):
        runs = [run("Lint (Checkstyle)", "failure", id_=1),
                run("Testes unitários e cobertura", status="queued", id_=2)]
        self.assertEqual(avaliar_ci(runs), ("vermelho", ["Lint (Checkstyle)"]))

    def test_ci_vale_o_run_mais_recente_por_nome(self):
        runs = todos_verdes()
        runs.insert(0, run("Lint (Checkstyle)", "failure", id_=0))
        self.assertEqual(avaliar_ci(runs)[0], "verde")
        runs.append(run("Lint (Checkstyle)", "failure", id_=99))
        self.assertEqual(avaliar_ci(runs), ("vermelho", ["Lint (Checkstyle)"]))

    def test_ci_ignora_checks_de_outros_nomes(self):
        runs = todos_verdes() + [run("GitGuardian Security Checks", "failure", id_=50)]
        self.assertEqual(avaliar_ci(runs), ("verde", []))

    def test_ci_nome_trocado_nunca_passa(self):
        runs = todos_verdes()
        runs[0] = run("Lint", id_=1)
        self.assertEqual(avaliar_ci(runs), ("pendente", ["Lint (Checkstyle)"]))

    def test_estado_ida_e_volta(self):
        with tempfile.TemporaryDirectory() as tmp:
            caminho = Path(tmp) / "sub" / "deploy.json"
            estado = {"no_ar": SHA, "commits": {SHA: {"resultado": "no_ar", "tentativas": 1}}}
            salvar_estado(caminho, estado)
            self.assertEqual(carregar_estado(caminho), estado)

    def test_estado_ausente_vira_vazio(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(carregar_estado(Path(tmp) / "nao.json"), {"no_ar": None, "commits": {}})

    def test_estado_corrompido_vira_vazio(self):
        with tempfile.TemporaryDirectory() as tmp:
            for conteudo in ("{quebrado", "[1, 2]", '{"no_ar": 1}'):
                with self.subTest(conteudo=conteudo):
                    caminho = Path(tmp) / "deploy.json"
                    caminho.write_text(conteudo, encoding="utf-8")
                    self.assertEqual(carregar_estado(caminho), {"no_ar": None, "commits": {}})

    def test_estado_limita_50_commits_e_preserva_no_ar(self):
        with tempfile.TemporaryDirectory() as tmp:
            caminho = Path(tmp) / "deploy.json"
            commits = {f"{i:040x}": {"resultado": "falhou"} for i in range(LIMITE_COMMITS + 10)}
            salvar_estado(caminho, {"no_ar": f"{0:040x}", "commits": commits})
            lido = carregar_estado(caminho)
            self.assertEqual(LIMITE_COMMITS, 50)
            self.assertEqual(len(lido["commits"]), 50)
            self.assertEqual(next(iter(lido["commits"])), f"{10:040x}")  # descarta os mais antigos
            self.assertEqual(lido["no_ar"], f"{0:040x}")
            self.assertFalse(list(Path(tmp).glob("*.tmp")))  # gravação atômica não deixa sobra

    def test_mensagens_primeira_linha_e_sha_curto(self):
        casos = [
            (mensagem_sucesso(SHA, "feat: x", 192), "✅ deploy 0123456 no ar"),
            (mensagem_falha(SHA, "feat: x", "saúde", "log"), "❌ deploy 0123456 falhou (saúde)"),
            (mensagem_ci_vermelho(SHA, "feat: x", ["Lint (Checkstyle)"]), "⛔ 0123456 não sobe: CI vermelho"),
            (mensagem_ci_incompleto(SHA, "feat: x", 60), "⏳ 0123456 sem CI completo há 60 min"),
        ]
        for texto, primeira in casos:
            with self.subTest(primeira=primeira):
                self.assertEqual(texto.splitlines()[0], primeira)
                self.assertIn("feat: x", texto)
                self.assertNotIn(SHA, texto)

    def test_mensagem_ci_vermelho_lista_os_checks(self):
        self.assertIn("Lint (Checkstyle)", mensagem_ci_vermelho(SHA, "t", ["Lint (Checkstyle)"]))

    def test_mensagem_sucesso_traz_duracao(self):
        self.assertIn("3 min 12 s", mensagem_sucesso(SHA, "t", 192))

    def test_mensagem_falha_corta_em_4000(self):
        texto = mensagem_falha(SHA, "t", "deploy.sh", "x" * 10000)
        self.assertLessEqual(len(texto), 4000)
        self.assertTrue(texto.startswith("❌ deploy 0123456 falhou (deploy.sh)"))
        self.assertTrue(texto.rstrip().endswith("x"))  # o que importa é o fim do log

    def test_mensagens_preservam_acentos(self):
        texto = mensagem_falha(SHA, "correção de ação", "saúde", "não subiu")
        self.assertIn("correção de ação", texto)
        self.assertIn("não subiu", texto)
        self.assertEqual(json.loads(json.dumps(texto)), texto)


class ServidorFalso:
    """HTTP local que responde o status/corpo configurados e guarda as requisições."""

    def __init__(self, status=200, corpo=b"{}"):
        self.status, self.corpo, self.requisicoes = status, corpo, []
        dono = self

        class Handler(BaseHTTPRequestHandler):
            def _responder(self):
                tamanho = int(self.headers.get("Content-Length") or 0)
                dono.requisicoes.append({"caminho": self.path, "cabecalhos": dict(self.headers),
                                         "corpo": self.rfile.read(tamanho).decode("utf-8")})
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


class ExecutarFalso:
    """Faz o papel de subprocess.run: responde pelo comando e guarda as chamadas."""

    def __init__(self, responder):
        self.responder, self.chamadas = responder, []

    def __call__(self, cmd, **kwargs):
        self.chamadas.append((list(cmd), kwargs))
        saida, codigo = self.responder(list(cmd), kwargs)
        if kwargs.get("check") and codigo != 0:
            raise subprocess.CalledProcessError(codigo, cmd)
        return subprocess.CompletedProcess(cmd, codigo, stdout=saida, stderr="")


def docker_falso(observacoes):
    """Cada observação: (status, reinicios, log). Avança uma a cada `docker inspect`."""
    passo = {"i": -1}

    def responder(cmd, _kw):
        if cmd[:2] == ["docker", "inspect"]:
            passo["i"] = min(passo["i"] + 1, len(observacoes) - 1)
            status, reinicios, _ = observacoes[passo["i"]]
            return f"{status} {reinicios}\n", 0
        if "ps" in cmd:
            return "abc123\n", 0
        if "logs" in cmd:
            return observacoes[max(passo["i"], 0)][2], 0
        return "", 0
    return ExecutarFalso(responder)


INICIO = datetime(2026, 12, 10, 20, 0, tzinfo=timezone.utc)


class IntegracoesTest(unittest.TestCase):
    def test_buscar_check_runs_ok_manda_user_agent(self):
        corpo = json.dumps({"total_count": 1, "check_runs": [run("Lint (Checkstyle)")]}).encode()
        with ServidorFalso(200, corpo) as s:
            runs = buscar_check_runs(SHA, api_base=s.url)
            req = s.requisicoes[0]
        self.assertEqual(runs, [run("Lint (Checkstyle)")])
        self.assertTrue(req["caminho"].startswith(f"/repos/cauacouto/btc-monitor/commits/{SHA}/check-runs"))
        self.assertIn("per_page=100", req["caminho"])
        self.assertEqual(req["cabecalhos"].get("User-Agent"), "btc-monitor-deploy")
        self.assertEqual(req["cabecalhos"].get("Accept"), "application/vnd.github+json")

    def test_buscar_check_runs_403_500_json_ruim_e_rede_viram_indisponivel(self):
        for status, corpo in ((403, b'{"message": "rate limit"}'), (500, b""), (200, b"{quebrado"),
                              (200, b'{"outra": 1}')):
            with self.subTest(status=status, corpo=corpo), ServidorFalso(status, corpo) as s:
                with self.assertRaises(GithubIndisponivel):
                    buscar_check_runs(SHA, api_base=s.url)
        with self.assertRaises(GithubIndisponivel):
            buscar_check_runs(SHA, api_base=url_porta_fechada(), timeout=2)

    def test_sha_remoto_faz_fetch_e_le_origin_main(self):
        executar = ExecutarFalso(lambda cmd, kw: (SHA + "\n", 0) if "rev-parse" in cmd else ("", 0))
        self.assertEqual(sha_remoto(Path("/repo"), executar), SHA)
        self.assertEqual(executar.chamadas[0][0], ["git", "fetch", "-q", "origin", "main"])
        self.assertEqual(executar.chamadas[1][0], ["git", "rev-parse", "origin/main"])
        self.assertEqual(executar.chamadas[0][1].get("cwd"), Path("/repo"))

    def test_sha_remoto_erro_do_git_levanta(self):
        executar = ExecutarFalso(lambda cmd, kw: ("", 128))
        with self.assertRaises(subprocess.CalledProcessError):
            sha_remoto(Path("/repo"), executar)

    def test_titulo_commit(self):
        executar = ExecutarFalso(lambda cmd, kw: ("feat: coisa nova\n", 0))
        self.assertEqual(titulo_commit(Path("/repo"), SHA, executar), "feat: coisa nova")
        self.assertEqual(executar.chamadas[0][0], ["git", "log", "-1", "--format=%s", SHA])

    def test_rodar_deploy_grava_saida_e_devolve_codigo(self):
        def responder(cmd, kw):
            kw["stdout"].write("construindo...\nsubiu\n")
            return "", 0 if cmd[1] == SHA else 1
        with tempfile.TemporaryDirectory() as tmp:
            saida = Path(tmp) / "deploy-saida.log"
            executar = ExecutarFalso(responder)
            self.assertTrue(rodar_deploy(Path("/repo"), SHA, saida, executar))
            self.assertEqual(executar.chamadas[0][0], ["./scripts/deploy.sh", SHA])
            self.assertEqual(executar.chamadas[0][1]["stderr"], subprocess.STDOUT)
            self.assertIn("subiu", saida.read_text(encoding="utf-8"))
            self.assertFalse(rodar_deploy(Path("/repo"), "f" * 40, saida, executar))

    def test_rodar_deploy_timeout_devolve_false(self):
        def responder(cmd, kw):
            raise subprocess.TimeoutExpired(cmd, kw.get("timeout"))
        with tempfile.TemporaryDirectory() as tmp:
            self.assertFalse(rodar_deploy(Path("/repo"), SHA, Path(tmp) / "s.log", ExecutarFalso(responder)))

    def test_saude_ok_sem_recriar_conteiner(self):
        executar = docker_falso([("running", 3, "INFO preço coletado: BTCUSDT 91000\n")])
        dormidas = []
        self.assertEqual(app_saudavel(Path("/repo"), INICIO, executar, dormidas.append), (True, ""))
        logs = [c for c, _ in executar.chamadas if "logs" in c]
        self.assertIn("--since", logs[0])
        self.assertIn("2026-12-10T20:00:00Z", logs[0])

    def test_saude_espera_app_subir(self):
        executar = docker_falso([("restarting", 0, ""), ("running", 0, ""),
                                 ("running", 0, "preço coletado: ETHUSDT")])
        dormidas = []
        self.assertEqual(app_saudavel(Path("/repo"), INICIO, executar, dormidas.append), (True, ""))
        self.assertEqual(dormidas, [10, 10])

    def test_saude_reinicio_falha(self):
        executar = docker_falso([("running", 0, ""), ("running", 1, "preço coletado")])
        self.assertEqual(app_saudavel(Path("/repo"), INICIO, executar, lambda s: None),
                         (False, "app reiniciou"))

    def test_saude_timeout_sem_log(self):
        executar = docker_falso([("exited", 0, "erro ao subir")])
        dormidas = []
        ok, motivo = app_saudavel(Path("/repo"), INICIO, executar, dormidas.append)
        self.assertFalse(ok)
        self.assertEqual(len(dormidas), 180 // 10)
        self.assertIn("180 s", motivo)
        self.assertIn("exited", motivo)

    def test_enviar_usa_so_o_bot_de_ops(self):
        env = {"TELEGRAM_BOT_TOKEN": "prd", "TELEGRAM_CHAT_ID": "-100canal",
               "OPS_TELEGRAM_BOT_TOKEN": "ops", "OPS_TELEGRAM_CHAT_ID": "42"}
        with ServidorFalso(200, b'{"ok": true}') as s:
            self.assertTrue(criar_enviar(env, api_base=s.url)("oi"))
            caminhos = [r["caminho"] for r in s.requisicoes]
            corpo = s.requisicoes[0]["corpo"]
        self.assertEqual(caminhos, ["/botops/sendMessage"])
        self.assertIn("chat_id=42", corpo)
        self.assertNotIn("canal", corpo)

    def test_enviar_sem_ops_nao_faz_requisicao(self):
        env = {"TELEGRAM_BOT_TOKEN": "prd", "TELEGRAM_CHAT_ID": "-100canal"}
        with ServidorFalso(200, b'{"ok": true}') as s:
            with self.assertLogs("deploy", "WARNING") as logs:
                self.assertFalse(criar_enviar(env, api_base=s.url)("oi"))
            self.assertEqual(s.requisicoes, [])
        self.assertIn("sem OPS_TELEGRAM_*", logs.output[0])

    def test_ultimas_linhas(self):
        with tempfile.TemporaryDirectory() as tmp:
            arquivo = Path(tmp) / "s.log"
            self.assertEqual(ultimas_linhas(arquivo), "")
            arquivo.write_text("".join(f"linha {i}\n" for i in range(30)), encoding="utf-8")
            self.assertEqual(ultimas_linhas(arquivo, 3), "linha 27\nlinha 28\nlinha 29")


if __name__ == "__main__":
    unittest.main()
