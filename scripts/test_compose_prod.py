"""Testes do docker-compose.prod.yml: o modo enxuto (padrão) e o completo (perfil observabilidade).

Usam o próprio `docker compose config`, sem subir nada. Pulados onde não há Docker Compose.
"""

import json
import os
import shutil
import subprocess
import unittest
from pathlib import Path

RAIZ = Path(__file__).resolve().parent.parent
VARIAVEIS_DO_MODO = ("COMPOSE_PROFILES", "OTEL_ATIVO", "APP_MEM_LIMIT", "KAFKA_HEAP_OPTS",
                     "GRAFANA_OTLP_ENDPOINT", "GRAFANA_OTLP_AUTH")
OBSERVABILIDADE = {"otel-collector", "jaeger", "prometheus", "loki", "grafana"}


def _compose_disponivel() -> bool:
    if not shutil.which("docker"):
        return False
    return subprocess.run(["docker", "compose", "version"], capture_output=True).returncode == 0


@unittest.skipUnless(_compose_disponivel(), "precisa do docker compose")
class ComposeProdTest(unittest.TestCase):
    def _config(self, **variaveis) -> dict:
        env = {k: v for k, v in os.environ.items() if k not in VARIAVEIS_DO_MODO}
        env.update(variaveis)
        r = subprocess.run(["docker", "compose", "-f", "docker-compose.prod.yml", "config", "--format", "json"],
                           cwd=RAIZ, env=env, capture_output=True, text=True, encoding="utf-8")
        self.assertEqual(r.returncode, 0, r.stderr)
        return json.loads(r.stdout)

    def test_enxuto_por_padrao_so_app_kafka_e_postgres(self):
        self.assertEqual(set(self._config()["services"]), {"postgres", "kafka", "app"})

    def test_enxuto_desliga_o_otel_e_aperta_a_memoria(self):
        servicos = self._config()["services"]
        self.assertEqual(servicos["app"]["environment"]["OTEL_ATIVO"], "false")
        self.assertEqual(servicos["app"]["mem_limit"], str(640 * 1024 * 1024))
        self.assertEqual(servicos["kafka"]["environment"]["KAFKA_HEAP_OPTS"], "-Xms128m -Xmx256m")

    def test_heap_do_app_deixa_espaco_para_o_que_fica_fora_dele(self):
        # medido: ~130 MB fora do heap (metaspace, threads, Java2D); com 75% de 640m sobraria só 160m
        opcoes = self._config()["services"]["app"]["environment"]["JAVA_OPTS"]
        self.assertIn("-XX:MaxRAMPercentage=60", opcoes)
        self.assertIn("-Djava.awt.headless=true", opcoes)

    def test_completo_com_perfil_observabilidade(self):
        servicos = self._config(COMPOSE_PROFILES="observabilidade", OTEL_ATIVO="true", APP_MEM_LIMIT="768m",
                                KAFKA_HEAP_OPTS="-Xms256m -Xmx512m")["services"]
        self.assertTrue(OBSERVABILIDADE <= set(servicos))
        self.assertEqual(servicos["app"]["environment"]["OTEL_ATIVO"], "true")
        self.assertEqual(servicos["app"]["mem_limit"], str(768 * 1024 * 1024))
        self.assertEqual(servicos["kafka"]["environment"]["KAFKA_HEAP_OPTS"], "-Xms256m -Xmx512m")

    def test_app_nao_exige_o_collector_no_modo_enxuto(self):
        dependencias = self._config()["services"]["app"]["depends_on"]
        self.assertFalse(dependencias.get("otel-collector", {}).get("required", False))
        self.assertTrue(dependencias["kafka"]["required"])
        self.assertTrue(dependencias["postgres"]["required"])

    def test_variavel_vazia_no_doppler_nao_zera_o_padrao(self):
        servicos = self._config(APP_MEM_LIMIT="", KAFKA_HEAP_OPTS="", OTEL_ATIVO="")["services"]
        self.assertEqual(servicos["app"]["mem_limit"], str(640 * 1024 * 1024))
        self.assertEqual(servicos["kafka"]["environment"]["KAFKA_HEAP_OPTS"], "-Xms128m -Xmx256m")
        self.assertEqual(servicos["app"]["environment"]["OTEL_ATIVO"], "false")

    def test_sem_grafana_cloud_o_otel_vai_para_o_collector(self):
        ambiente = self._config()["services"]["app"]["environment"]
        self.assertEqual(ambiente["OTEL_ENDPOINT"], "http://otel-collector:4318")
        self.assertEqual(ambiente["OTEL_AUTH"], "")

    def test_com_grafana_cloud_o_otel_vai_direto_com_autenticacao(self):
        ambiente = self._config(GRAFANA_OTLP_ENDPOINT="https://otlp-gateway-prod-x.grafana.net/otlp",
                                GRAFANA_OTLP_AUTH="Basic abc123")["services"]["app"]["environment"]
        self.assertEqual(ambiente["OTEL_ENDPOINT"], "https://otlp-gateway-prod-x.grafana.net/otlp")
        self.assertEqual(ambiente["OTEL_AUTH"], "Basic abc123")

    def test_grafana_cloud_vazio_no_doppler_volta_para_o_collector(self):
        ambiente = self._config(GRAFANA_OTLP_ENDPOINT="", GRAFANA_OTLP_AUTH="")["services"]["app"]["environment"]
        self.assertEqual(ambiente["OTEL_ENDPOINT"], "http://otel-collector:4318")


if __name__ == "__main__":
    unittest.main()
