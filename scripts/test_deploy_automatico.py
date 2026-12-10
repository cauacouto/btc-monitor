"""Testes do deploy automático. Rodar: python -m unittest discover -s scripts -p "test_*.py" -v

Nenhum teste fala com GitHub, Telegram ou Docker reais.
"""

import json
import tempfile
import unittest
from pathlib import Path

from deploy_automatico import (
    CHECKS_EXIGIDOS,
    LIMITE_COMMITS,
    avaliar_ci,
    carregar_estado,
    mensagem_ci_incompleto,
    mensagem_ci_vermelho,
    mensagem_falha,
    mensagem_sucesso,
    salvar_estado,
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


if __name__ == "__main__":
    unittest.main()
