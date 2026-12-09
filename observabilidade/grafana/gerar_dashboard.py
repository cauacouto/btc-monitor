"""Gera dashboards/btc-monitor.json. Rodar depois de mudar o dashboard: python observabilidade/grafana/gerar_dashboard.py"""
import json
from pathlib import Path

PROM = {"type": "prometheus", "uid": "prometheus"}
LOKI = {"type": "loki", "uid": "loki"}
paineis = []
_id = 0


def painel(tipo, titulo, x, y, w, h, alvos, fonte=PROM, unidade=None, extra=None, descricao=None):
    global _id
    _id += 1
    p = {
        "id": _id, "type": tipo, "title": titulo, "datasource": fonte,
        "gridPos": {"x": x, "y": y, "w": w, "h": h},
        "targets": [dict(refId=chr(65 + i), datasource=fonte, **a) for i, a in enumerate(alvos)],
        "fieldConfig": {"defaults": {}, "overrides": []},
        "options": {},
    }
    if descricao:
        p["description"] = descricao
    if unidade:
        p["fieldConfig"]["defaults"]["unit"] = unidade
    if extra:
        for chave, valor in extra.items():
            if chave == "defaults":
                p["fieldConfig"]["defaults"].update(valor)
            else:
                p[chave] = valor
    paineis.append(p)
    return p


def linha(titulo, y):
    global _id
    _id += 1
    paineis.append({"id": _id, "type": "row", "title": titulo, "collapsed": False,
                    "gridPos": {"x": 0, "y": y, "w": 24, "h": 1}, "panels": []})


def prom(expr, legenda=None, instantanea=False):
    alvo = {"expr": expr, "range": not instantanea, "instant": instantanea}
    if legenda:
        alvo["legendFormat"] = legenda
    return alvo


# ---------- Mercado ----------
linha("Mercado", 0)
painel("stat", "Preço atual", 0, 1, 24, 4,
       [prom('btc_preco{simbolo=~"$simbolo"}', "{{simbolo}}", instantanea=True)],
       unidade="currencyUSD",
       extra={"options": {"reduceOptions": {"calcs": ["lastNotNull"]}, "colorMode": "none",
                          "graphMode": "area", "textMode": "value_and_name"}})
painel("timeseries", "Preço: $simbolo", 0, 5, 8, 7,
       [prom('btc_preco{simbolo=~"$simbolo"}', "{{simbolo}}")],
       unidade="currencyUSD",
       extra={"repeat": "simbolo", "repeatDirection": "h", "maxPerRow": 3,
              "options": {"legend": {"showLegend": False}}})
painel("bargauge", "Alertas no período", 0, 12, 12, 7,
       [prom('sum by (simbolo, direcao) (increase(btc_alertas_total[$__range]))', "{{simbolo}} {{direcao}}",
             instantanea=True)],
       extra={"options": {"orientation": "horizontal", "displayMode": "gradient"},
              "defaults": {"decimals": 0, "min": 0}},
       descricao="Alertas de movimentação enviados no intervalo do dashboard.")
painel("stat", "Resumo do último dia", 12, 12, 6, 7,
       [prom("max(btc_resumo_pendente)", instantanea=True)],
       extra={"defaults": {"mappings": [{"type": "value", "options": {
           "0": {"text": "Enviado", "color": "green"}, "1": {"text": "Pendente", "color": "red"}}}],
           "color": {"mode": "thresholds"},
           "thresholds": {"mode": "absolute", "steps": [{"color": "green", "value": None}, {"color": "red", "value": 1}]}},
           "options": {"colorMode": "background", "reduceOptions": {"calcs": ["lastNotNull"]}}},
       descricao="Pendente entre 00:00 UTC (21h Brasília) e o envio; alerta se passar de 4 h.")
painel("stat", "IA sem resposta (24 h)", 18, 12, 6, 7,
       [prom("sum(increase(btc_ia_sem_resposta_total[24h])) or vector(0)", instantanea=True)],
       extra={"defaults": {"decimals": 0, "color": {"mode": "thresholds"},
                           "thresholds": {"mode": "absolute", "steps": [{"color": "green", "value": None},
                                                                        {"color": "red", "value": 1}]}},
              "options": {"colorMode": "background", "reduceOptions": {"calcs": ["lastNotNull"]}}},
       descricao="Resumos que saíram sem análise porque nenhum provedor de IA respondeu.")

# ---------- Fluxo ----------
linha("Fluxo: coleta, Kafka e integrações", 19)
painel("timeseries", "Coletas na Binance (a cada 5 min)", 0, 20, 8, 8,
       [prom("sum by (resultado) (increase(btc_coletas_total[5m]))", "{{resultado}}")],
       extra={"defaults": {"decimals": 0}},
       descricao="~10 por 5 min com coleta a cada 30 s. Falha = Binance fora ou bloqueada.")
painel("timeseries", "Latência da Binance (p95)", 8, 20, 8, 8,
       [prom('histogram_quantile(0.95, sum by (le, uri) (rate(http_client_requests_milliseconds_bucket{client_name="api.binance.com"}[5m])))',
             "{{uri}}")],
       unidade="ms")
painel("timeseries", "Processamento nos consumidores Kafka (p95)", 16, 20, 8, 8,
       [prom("histogram_quantile(0.95, sum by (le, messaging_kafka_consumer_group) "
             "(rate(spring_kafka_listener_milliseconds_bucket[5m])))", "{{messaging_kafka_consumer_group}}")],
       unidade="ms")
painel("timeseries", "Lag dos consumidores", 0, 28, 8, 8,
       [prom('max by (client_id) (kafka_consumer_fetch_manager_records_lag_max{topic=~"btc\\\\..*"})', "{{client_id}}")],
       extra={"defaults": {"decimals": 0, "min": 0}},
       descricao="Mensagens esperando para serem lidas. Deve ficar perto de zero.")
painel("timeseries", "Envios ao Telegram", 8, 28, 8, 8,
       [prom("sum by (metodo, resultado) (increase(btc_telegram_envios_total[1h]))", "{{metodo}} {{resultado}}")],
       extra={"defaults": {"decimals": 0}, "options": {"legend": {"displayMode": "list"}}})
painel("timeseries", "Chamadas de IA por provedor", 16, 28, 8, 8,
       [prom("sum by (provedor, resultado) (increase(btc_ia_chamadas_total[24h]))", "{{provedor}} {{resultado}}")],
       extra={"defaults": {"decimals": 0}},
       descricao="Falha num provedor = o roteador passou para o próximo.")

# ---------- JVM ----------
linha("JVM", 36)
painel("timeseries", "Memória heap", 0, 37, 8, 7,
       [prom('sum(jvm_memory_used_bytes{area="heap"})', "usada"),
        prom('sum(jvm_memory_max_bytes{area="heap"})', "máxima")],
       unidade="bytes")
painel("timeseries", "CPU do processo", 8, 37, 8, 7,
       [prom("process_cpu_usage", "cpu")], unidade="percentunit")
painel("timeseries", "Logs por nível", 16, 37, 8, 7,
       [prom("sum by (level) (increase(logback_events_total[5m]))", "{{level}}")],
       extra={"defaults": {"decimals": 0}})

# ---------- Logs ----------
linha("Logs", 44)
painel("logs", "Logs da aplicação", 0, 45, 24, 12,
       [{"expr": '{service_name="bc-monitor"} | severity_text=~"$nivel" |~ "(?i)$busca"', "queryType": "range"}],
       fonte=LOKI,
       extra={"options": {"showTime": True, "wrapLogMessage": True, "sortOrder": "Descending",
                          "enableLogDetails": True}},
       descricao="Abra uma linha e clique no trace_id para ver o trace no Jaeger.")

dashboard = {
    "uid": "btc-monitor",
    "title": "btc-monitor",
    "tags": ["btc-monitor"],
    "timezone": "America/Sao_Paulo",
    "refresh": "30s",
    "time": {"from": "now-6h", "to": "now"},
    "schemaVersion": 41,
    "editable": False,
    "templating": {"list": [
        {"name": "simbolo", "label": "Moeda", "type": "query", "datasource": PROM,
         "query": {"query": "label_values(btc_preco, simbolo)", "refId": "simbolo"},
         "definition": "label_values(btc_preco, simbolo)",
         "multi": True, "includeAll": True, "current": {"text": "All", "value": "$__all"}, "refresh": 2},
        {"name": "nivel", "label": "Nível do log", "type": "custom",
         "query": "INFO,WARN,ERROR", "multi": True, "includeAll": True,
         "current": {"text": "All", "value": "$__all"}, "allValue": ".*"},
        {"name": "busca", "label": "Buscar nos logs", "type": "textbox", "query": "", "current": {"text": "", "value": ""}},
    ]},
    "panels": paineis,
}

destino = Path(__file__).parent / "dashboards" / "btc-monitor.json"
destino.write_text(json.dumps(dashboard, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("gerado:", destino, "-", len(paineis), "painéis")
