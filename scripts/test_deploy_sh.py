"""Testes do scripts/deploy.sh com git de verdade e doppler/docker falsos.

Rodam só onde há sh + flock (o CI Linux). No Windows são pulados.
"""

import os
import shutil
import stat
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

DEPLOY_SH = Path(__file__).resolve().parent / "deploy.sh"

DOPPLER_FALSO = """#!/bin/sh
# doppler run -- comando...: descarta até o "--" e roda o comando com segredos falsos
while [ "$#" -gt 0 ] && [ "$1" != "--" ]; do shift; done
shift
export DB_USER=x DB_PASSWORD=x TELEGRAM_BOT_TOKEN=x TELEGRAM_CHAT_ID=x GRAFANA_ADMIN_PASSWORD=x
# simula um segredo que não está no Doppler
if [ -n "${SEM_SEGREDO:-}" ]; then unset "$SEM_SEGREDO"; fi
exec "$@"
"""

DOCKER_FALSO = """#!/bin/sh
echo "$@" >> "$FAKE_DOCKER_LOG"
"""


@unittest.skipIf(os.name == "nt" or not shutil.which("flock"), "precisa de sh + flock (roda no CI Linux)")
class DeployShTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        bin_falso = self.tmp / "bin"
        bin_falso.mkdir()
        for nome, conteudo in (("doppler", DOPPLER_FALSO), ("docker", DOCKER_FALSO)):
            arquivo = bin_falso / nome
            arquivo.write_text(conteudo)
            arquivo.chmod(arquivo.stat().st_mode | stat.S_IEXEC)
        self.log_docker = self.tmp / "docker.log"
        self.env = {**os.environ, "PATH": f"{bin_falso}{os.pathsep}{os.environ['PATH']}",
                    "FAKE_DOCKER_LOG": str(self.log_docker),
                    "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@t", "GIT_COMMITTER_NAME": "t",
                    "GIT_COMMITTER_EMAIL": "t@t"}

        origem = self.tmp / "origem.git"
        self._git("init", "-q", "--bare", "-b", "main", str(origem), cwd=self.tmp)
        trabalho = self.tmp / "trabalho"
        self._git("clone", "-q", str(origem), str(trabalho), cwd=self.tmp)
        (trabalho / "scripts").mkdir()
        shutil.copy(DEPLOY_SH, trabalho / "scripts" / "deploy.sh")
        (trabalho / "scripts" / "deploy.sh").chmod(0o755)
        (trabalho / "docker-compose.prod.yml").write_text("")
        self.a = self._commit(trabalho, "A")
        self._git("push", "-q", "origin", "HEAD:main", cwd=trabalho)
        self.vm = self.tmp / "vm"
        self._git("clone", "-q", "-b", "main", str(origem), str(self.vm), cwd=self.tmp)
        self.b = self._commit(trabalho, "B")
        self.c = self._commit(trabalho, "C")
        self._git("push", "-q", "origin", "HEAD:main", cwd=trabalho)

    def _git(self, *args, cwd):
        return subprocess.run(["git", *args], cwd=cwd, env=getattr(self, "env", None), check=True,
                              capture_output=True, text=True).stdout.strip()

    def _commit(self, repo, nome):
        (repo / f"{nome}.txt").write_text(nome)
        self._git("add", "-A", cwd=repo)
        self._git("commit", "-q", "-m", nome, cwd=repo)
        return self._git("rev-parse", "HEAD", cwd=repo)

    def _deploy(self, *args):
        return subprocess.run(["sh", str(self.vm / "scripts" / "deploy.sh"), *args], env=self.env,
                              capture_output=True, text=True, timeout=60)

    def _head(self):
        return self._git("rev-parse", "HEAD", cwd=self.vm)

    def test_com_sha_sobe_exatamente_aquele_commit(self):
        r = self._deploy(self.b)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self._head(), self.b)
        self.assertIn("compose -f docker-compose.prod.yml up -d --build", self.log_docker.read_text())

    def test_sem_argumento_sobe_o_topo_da_main(self):
        r = self._deploy()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self._head(), self.c)

    def test_sha_invalido_nao_mexe_no_repo(self):
        r = self._deploy("main;true")
        self.assertEqual(r.returncode, 2, r.stdout + r.stderr)
        self.assertEqual(self._head(), self.a)
        self.assertFalse(self.log_docker.exists())

    def test_sha_ja_superado_sai_com_3_sem_subir(self):
        self.assertEqual(self._deploy().returncode, 0)  # deploy manual já levou a VM até C
        self.log_docker.unlink()
        r = self._deploy(self.b)
        self.assertEqual(r.returncode, 3, r.stdout + r.stderr)
        self.assertEqual(self._head(), self.c)
        self.assertFalse(self.log_docker.exists())

    def test_root_e_recusado(self):
        bin_root = self.tmp / "bin-root"
        bin_root.mkdir()
        falso = bin_root / "id"
        falso.write_text('#!/bin/sh\n[ "$1" = "-u" ] && { echo 0; exit 0; }\nexec /usr/bin/id "$@"\n')
        falso.chmod(0o755)
        self.env["PATH"] = f"{bin_root}{os.pathsep}{self.env['PATH']}"
        r = self._deploy(self.b)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("root", r.stdout + r.stderr)
        self.assertEqual(self._head(), self.a)
        self.assertFalse((self.vm / ".git" / "deploy.lock").exists())

    def test_modo_enxuto_nao_exige_senha_do_grafana(self):
        self.env["SEM_SEGREDO"] = "GRAFANA_ADMIN_PASSWORD"
        r = self._deploy(self.b)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self._head(), self.b)

    def test_modo_completo_exige_senha_do_grafana(self):
        self.env.update(SEM_SEGREDO="GRAFANA_ADMIN_PASSWORD", COMPOSE_PROFILES="ui,observabilidade")
        r = self._deploy(self.b)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("GRAFANA_ADMIN_PASSWORD", r.stdout + r.stderr)
        self.assertEqual(self._head(), self.a)

    def test_limpa_cache_de_build_antigo(self):
        r = self._deploy(self.b)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("builder prune -f --filter until=168h", self.log_docker.read_text())

    def test_trava_espera_outro_deploy(self):
        trava = self.vm / ".git" / "deploy.lock"
        segurando = subprocess.Popen(["flock", str(trava), "sleep", "3"])
        self.addCleanup(segurando.wait)
        time.sleep(0.5)
        inicio = time.monotonic()
        r = self._deploy(self.b)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertGreaterEqual(time.monotonic() - inicio, 2)


if __name__ == "__main__":
    unittest.main()
