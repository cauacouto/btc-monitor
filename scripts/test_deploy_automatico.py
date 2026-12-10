"""Testes do deploy automático. Rodar: python -m unittest discover -s scripts -p "test_*.py" -v

Nenhum teste fala com GitHub, Telegram ou Docker reais.
"""

import json
import shutil
import subprocess
import tempfile
import threading
import unittest
from datetime import datetime, timedelta, timezone
from unittest import mock
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from deploy_automatico import (
    CHECKS_EXIGIDOS,
    Dependencias,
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
    principal,
    rodada,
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
            estado = {"no_ar": SHA, "commits": {SHA: {"visto_em": "2026-12-10T20:00:00+00:00",
                                                      "resultado": "no_ar", "tentativas": 1}}}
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
            commits = {f"{i:040x}": {"visto_em": "2026-12-10T20:00:00+00:00", "resultado": "falhou"}
                       for i in range(LIMITE_COMMITS + 10)}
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

    def test_mensagem_falha_diz_o_que_esta_rodando_por_etapa(self):
        build = mensagem_falha(SHA, "t", "deploy.sh", "log").lower()
        self.assertIn("a versão anterior deve continuar no ar", build)
        saude = mensagem_falha(SHA, "t", "saúde", "log").lower()
        self.assertIn("a versão nova está rodando e não ficou saudável", saude)
        self.assertIn("seção 9 de docs/deploy-oracle.md", saude)
        self.assertNotIn("versão anterior", saude)
        self.assertIn("estado incerto", mensagem_falha(SHA, "t", "interrompido", "log").lower())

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

    def test_rodar_deploy_grava_saida_e_mapeia_codigos(self):
        codigo = {"valor": 0}

        def responder(cmd, kw):
            kw["stdout"].write("construindo...\nsubiu\n")
            return "", codigo["valor"]
        with tempfile.TemporaryDirectory() as tmp:
            saida = Path(tmp) / "deploy-saida.log"
            executar = ExecutarFalso(responder)
            for valor, esperado in ((0, "ok"), (1, "falhou"), (2, "falhou"), (3, "superado"),
                                    (124, "tempo_esgotado"), (137, "tempo_esgotado")):
                with self.subTest(codigo=valor):
                    codigo["valor"] = valor
                    self.assertEqual(rodar_deploy(Path("/repo"), SHA, saida, executar), esperado)
            self.assertIn("subiu", saida.read_text(encoding="utf-8"))
        cmd, kw = executar.chamadas[0]
        # o timeout do coreutils mata o grupo de processos inteiro (docker compose junto), não só o sh
        self.assertEqual(cmd, ["timeout", "--kill-after=60", "2400", "./scripts/deploy.sh", SHA])
        self.assertEqual(kw["stderr"], subprocess.STDOUT)
        self.assertGreater(kw["timeout"], 2400 + 60)

    def test_rodar_deploy_timeout_do_python_devolve_tempo_esgotado(self):
        def responder(cmd, kw):
            raise subprocess.TimeoutExpired(cmd, kw.get("timeout"))
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(rodar_deploy(Path("/repo"), SHA, Path(tmp) / "s.log", ExecutarFalso(responder)),
                             "tempo_esgotado")

    def test_rodar_deploy_erro_ao_executar_vira_falhou(self):
        def responder(cmd, kw):
            raise PermissionError("sem permissão")
        with tempfile.TemporaryDirectory() as tmp:
            saida = Path(tmp) / "s.log"
            self.assertEqual(rodar_deploy(Path("/repo"), SHA, saida, ExecutarFalso(responder)), "falhou")
            self.assertIn("PermissionError", saida.read_text(encoding="utf-8"))

    def test_saude_docker_travado_nao_levanta(self):
        def responder(cmd, kw):
            if cmd[:2] == ["docker", "inspect"]:
                raise subprocess.TimeoutExpired(cmd, 60)
            return "abc\n", 0
        ok, motivo = app_saudavel(Path("/repo"), INICIO, ExecutarFalso(responder), lambda s: None)
        self.assertFalse(ok)
        self.assertIn("180 s", motivo)

    def test_saude_le_a_saida_do_docker_em_utf8(self):
        executar = docker_falso([("running", 0, "preço coletado")])
        app_saudavel(Path("/repo"), INICIO, executar, lambda s: None)
        for _, kw in executar.chamadas:
            self.assertEqual((kw.get("encoding"), kw.get("errors")), ("utf-8", "replace"))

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
        self.assertEqual(len(dormidas), 180 // 10 - 1)  # não dorme depois da última checagem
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


class Mundo:
    """Git, GitHub, docker, deploy.sh e Telegram falsos para a rodada."""

    def __init__(self):
        self.alvo, self.git_ok, self.deploy_codigo = SHA, True, 0
        self.saude = ("running", 0, "preço coletado: BTCUSDT")
        self.runs, self.github_erro, self.enviar_ok = todos_verdes(), False, True
        self.mensagens, self.deploys, self.api_chamadas, self.t = [], [], 0, INICIO
        self.tmp = Path(tempfile.mkdtemp())
        self.estado = self.tmp / "estado" / "deploy.json"
        self.saida = self.tmp / "estado" / "deploy-saida.log"

    def executar(self, cmd, **kw):
        codigo, saida = 0, ""
        if cmd[:2] == ["git", "fetch"]:
            codigo = 0 if self.git_ok else 1
        elif cmd[:2] == ["git", "rev-parse"]:
            saida = self.alvo + "\n"
        elif cmd[:2] == ["git", "log"]:
            saida = "feat: título do commit\n"
        elif "./scripts/deploy.sh" in cmd:
            self.deploys.append(cmd[-1])
            kw["stdout"].write("construindo\nerro no passo X\n")
            codigo = self.deploy_codigo
        elif "ps" in cmd:
            saida = "abc\n"
        elif cmd[:2] == ["docker", "inspect"]:
            saida = f"{self.saude[0]} {self.saude[1]}\n"
        elif "logs" in cmd:
            saida = self.saude[2]
        if kw.get("check") and codigo:
            raise subprocess.CalledProcessError(codigo, cmd)
        return subprocess.CompletedProcess(cmd, codigo, stdout=saida, stderr="")

    def buscar(self, sha):
        self.api_chamadas += 1
        if self.github_erro:
            raise GithubIndisponivel("fora")
        return self.runs

    def enviar(self, texto):
        self.mensagens.append(texto)
        return self.enviar_ok

    def deps(self):
        return Dependencias(executar=self.executar, buscar_check_runs=self.buscar, enviar=self.enviar,
                            dormir=lambda s: None, agora=lambda: self.t)

    def rodar(self):
        return rodada(Path("/repo"), self.estado, self.saida, self.deps())

    def lido(self):
        return carregar_estado(self.estado)


class RodadaTest(unittest.TestCase):
    def setUp(self):
        self.m = Mundo()
        self.addCleanup(shutil.rmtree, self.m.tmp, ignore_errors=True)

    def test_nada_novo_nao_chama_api(self):
        salvar_estado(self.m.estado, {"no_ar": SHA, "commits": {}})
        self.assertEqual(self.m.rodar(), "nada_novo")
        self.assertEqual((self.m.api_chamadas, self.m.deploys, self.m.mensagens), (0, [], []))

    def test_git_indisponivel_nao_faz_nada(self):
        self.m.git_ok = False
        self.assertEqual(self.m.rodar(), "git_indisponivel")
        self.assertEqual((self.m.api_chamadas, self.m.mensagens), (0, []))

    def test_primeira_rodada_com_estado_vazio_sobe_a_main(self):
        self.assertEqual(self.m.rodar(), "no_ar")
        self.assertEqual(self.m.deploys, [SHA])

    def test_sucesso_atualiza_no_ar_e_avisa(self):
        self.m.rodar()
        self.assertEqual(self.m.lido()["no_ar"], SHA)
        self.assertEqual(self.m.lido()["commits"][SHA]["resultado"], "no_ar")
        self.assertEqual(len(self.m.mensagens), 1)
        self.assertTrue(self.m.mensagens[0].startswith("✅ deploy"))
        self.assertIn("feat: título do commit", self.m.mensagens[0])

    def test_ci_pendente_aguarda_sem_aviso_e_avisa_uma_vez_apos_60_min(self):
        self.m.runs = todos_verdes()[:3]
        for minutos, avisos in ((0, 0), (59, 0), (60, 1), (62, 1)):
            with self.subTest(minutos=minutos):
                self.m.t = INICIO + timedelta(minutes=minutos)
                self.assertEqual(self.m.rodar(), "aguardando_ci")
                self.assertEqual(len(self.m.mensagens), avisos)
        self.assertTrue(self.m.mensagens[0].startswith("⏳"))
        self.assertEqual(self.m.deploys, [])

    def test_ci_vermelho_avisa_uma_vez_e_nao_sobe(self):
        self.m.runs[0] = run("Lint (Checkstyle)", "failure", id_=1)
        self.assertEqual(self.m.rodar(), "ci_vermelho")
        self.m.t += timedelta(minutes=11)
        self.assertEqual(self.m.rodar(), "ci_vermelho")
        self.assertEqual(len(self.m.mensagens), 1)
        self.assertTrue(self.m.mensagens[0].startswith("⛔"))
        self.assertEqual(self.m.deploys, [])

    def test_ci_vermelho_que_fica_verde_sobe_depois_de_10_min(self):
        self.m.runs[0] = run("Lint (Checkstyle)", "failure", id_=1)
        self.m.rodar()
        self.m.runs.append(run("Lint (Checkstyle)", id_=100))  # re-run passou
        self.m.t += timedelta(minutes=5)
        self.assertEqual(self.m.rodar(), "ignorado")
        self.assertEqual(self.m.api_chamadas, 1)
        self.m.t += timedelta(minutes=6)
        self.assertEqual(self.m.rodar(), "no_ar")
        self.assertEqual(self.m.deploys, [SHA])
        self.assertEqual([t[0] for t in self.m.mensagens], ["⛔", "✅"])

    def test_github_indisponivel_nao_mexe_nos_commits_nem_avisa(self):
        self.m.github_erro = True
        self.assertEqual(self.m.rodar(), "github_indisponivel")
        self.assertEqual(self.m.lido()["commits"], {})
        self.assertEqual((self.m.mensagens, self.m.deploys), ([], []))

    def test_problema_persistente_avisa_uma_vez_depois_de_1h_e_avisa_quando_volta(self):
        for erro in ("git", "github"):
            with self.subTest(erro=erro):
                self.setUp()
                salvar_estado(self.m.estado, {"no_ar": SHA, "commits": {}})
                self.m.alvo = "f" * 40
                setattr(self.m, "git_ok" if erro == "git" else "github_erro", erro != "git")
                for minutos, avisos in ((0, 0), (30, 0), (60, 1), (62, 1)):
                    self.m.t = INICIO + timedelta(minutes=minutos)
                    self.m.rodar()
                    self.assertEqual(len(self.m.mensagens), avisos, minutos)
                self.assertTrue(self.m.mensagens[0].startswith("⚠️ deploy automático parado há 60 min"))
                self.m.git_ok, self.m.github_erro, self.m.alvo = True, False, SHA
                self.assertEqual(self.m.rodar(), "nada_novo")
                self.assertEqual(len(self.m.mensagens), 2)
                self.assertTrue(self.m.mensagens[1].startswith("🔁 deploy automático voltou"))
                self.assertNotIn("problema", self.m.lido())

    def test_problema_curto_nao_avisa(self):
        self.m.git_ok = False
        self.m.rodar()
        self.m.t += timedelta(minutes=10)
        self.m.git_ok = True
        self.assertEqual(self.m.rodar(), "no_ar")
        self.assertEqual([t[0] for t in self.m.mensagens], ["✅"])
        self.assertNotIn("problema", self.m.lido())

    def test_problema_que_muda_de_tipo_recomeca_a_contagem(self):
        self.m.git_ok = False
        self.m.rodar()
        self.m.t += timedelta(minutes=50)
        self.m.git_ok, self.m.github_erro = True, True
        self.m.rodar()
        self.m.t += timedelta(minutes=20)
        self.m.rodar()
        self.assertEqual(self.m.mensagens, [])

    def test_deploy_superado_nao_avisa_e_nao_tenta_de_novo(self):
        self.m.deploy_codigo = 3
        self.assertEqual(self.m.rodar(), "superado")
        self.assertEqual(self.m.rodar(), "ignorado")
        self.assertEqual((self.m.deploys, self.m.mensagens), ([SHA], []))
        self.assertIsNone(self.m.lido()["no_ar"])

    def test_tempo_esgotado_avisa_estado_incerto(self):
        self.m.deploy_codigo = 124
        self.assertEqual(self.m.rodar(), "falhou")
        self.assertTrue(self.m.mensagens[0].startswith("❌ deploy 0123456 falhou (tempo esgotado)"))
        self.assertIn("estado incerto", self.m.mensagens[0].lower())

    def test_ci_vermelho_seguido_de_rerun_pendente_conta_a_espera_do_rerun(self):
        self.m.runs[0] = run("Lint (Checkstyle)", "failure", id_=1)
        self.m.rodar()
        self.m.runs[0] = run("Lint (Checkstyle)", status="in_progress", id_=2)  # re-run 70 min depois
        for minutos, avisos in ((70, 1), (129, 1), (130, 2)):
            self.m.t = INICIO + timedelta(minutes=minutos)
            self.assertEqual(self.m.rodar(), "aguardando_ci")
            self.assertEqual(len(self.m.mensagens), avisos, minutos)
        self.assertTrue(self.m.mensagens[1].startswith("⏳ 0123456 sem CI completo há 60 min"))

    def test_estado_com_registro_corrompido_nao_trava_a_rodada(self):
        for registro in ("texto", {"resultado": "ci_vermelho"}, {"visto_em": "ontem"},
                         {"visto_em": INICIO.isoformat(), "verificado_em": 5, "resultado": "ci_vermelho"}):
            with self.subTest(registro=registro):
                self.setUp()
                salvar_estado(self.m.estado, {"no_ar": None, "commits": {SHA: registro}})
                self.assertEqual(self.m.rodar(), "no_ar")

    def test_deploy_sh_falhou_marca_e_nao_repete(self):
        self.m.deploy_codigo = 1
        self.assertEqual(self.m.rodar(), "falhou")
        self.assertEqual(self.m.rodar(), "ignorado")
        self.assertEqual(self.m.deploys, [SHA])
        self.assertEqual(len(self.m.mensagens), 1)
        self.assertTrue(self.m.mensagens[0].startswith("❌ deploy 0123456 falhou (deploy.sh)"))
        self.assertIn("erro no passo X", self.m.mensagens[0])
        self.assertIsNone(self.m.lido()["no_ar"])

    def test_saude_falhou_avisa_com_motivo_e_nao_atualiza_no_ar(self):
        self.m.saude = ("exited", 0, "")
        self.assertEqual(self.m.rodar(), "falhou")
        self.assertTrue(self.m.mensagens[0].startswith("❌ deploy 0123456 falhou (saúde)"))
        self.assertIn("exited", self.m.mensagens[0])
        self.assertIsNone(self.m.lido()["no_ar"])

    def test_deployando_interrompido_tenta_de_novo_e_desiste_na_terceira(self):
        registro = {"visto_em": INICIO.isoformat(), "resultado": "deployando", "tentativas": 1}
        salvar_estado(self.m.estado, {"no_ar": None, "commits": {SHA: dict(registro)}})
        self.assertEqual(self.m.rodar(), "no_ar")
        self.assertEqual(self.m.deploys, [SHA])
        registro["tentativas"] = 2
        salvar_estado(self.m.estado, {"no_ar": None, "commits": {SHA: dict(registro)}})
        self.assertEqual(self.m.rodar(), "falhou")
        self.assertEqual(self.m.deploys, [SHA])  # não tentou a terceira
        self.assertTrue(self.m.mensagens[-1].startswith("❌ deploy 0123456 falhou (interrompido)"))

    def test_estado_fica_deployando_enquanto_o_deploy_roda(self):
        vistos = []
        original = self.m.executar

        def espiar(cmd, **kw):
            if "./scripts/deploy.sh" in cmd:
                vistos.append(carregar_estado(self.m.estado)["commits"][SHA]["resultado"])
            return original(cmd, **kw)
        self.m.executar = espiar
        self.m.rodar()
        self.assertEqual(vistos, ["deployando"])

    def test_aviso_que_falha_nao_muda_resultado(self):
        self.m.enviar_ok = False
        self.assertEqual(self.m.rodar(), "no_ar")
        self.assertEqual(self.m.lido()["no_ar"], SHA)


class PrincipalTest(unittest.TestCase):
    def test_principal_com_estado_em_tempdir_devolve_0(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch("deploy_automatico.rodada",
                                                              return_value="nada_novo") as falsa:
            estado = Path(tmp) / "deploy.json"
            self.assertEqual(principal(["--repo", tmp, "--estado", str(estado)]), 0)
        repo, caminho_estado, saida, deps = falsa.call_args.args
        self.assertEqual((repo, caminho_estado, saida), (Path(tmp), estado, Path(tmp) / "deploy-saida.log"))
        self.assertIsInstance(deps, Dependencias)

    def test_principal_erro_inesperado_devolve_1(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch("deploy_automatico.rodada",
                                                              side_effect=RuntimeError("bug")):
            with self.assertLogs("deploy", "ERROR"):
                self.assertEqual(principal(["--repo", tmp, "--estado", str(Path(tmp) / "e.json")]), 1)

    def test_principal_erro_repetido_por_1h_avisa_no_ops(self):
        mensagens = []
        with tempfile.TemporaryDirectory() as tmp, \
                mock.patch("deploy_automatico.rodada", side_effect=RuntimeError("bug")), \
                mock.patch("deploy_automatico.criar_enviar", return_value=lambda t: mensagens.append(t) or True):
            estado = Path(tmp) / "e.json"
            desde = datetime.now(timezone.utc) - timedelta(hours=2)
            salvar_estado(estado, {"no_ar": None, "commits": {},
                                   "problema": {"tipo": "erro inesperado (RuntimeError)",
                                                "desde": desde.isoformat(), "avisado": False}})
            with self.assertLogs("deploy", "ERROR"):
                principal(["--repo", tmp, "--estado", str(estado)])
            self.assertTrue(carregar_estado(estado)["problema"]["avisado"])
        self.assertEqual(len(mensagens), 1)
        self.assertIn("erro inesperado (RuntimeError)", mensagens[0])


if __name__ == "__main__":
    unittest.main()
