<p align="center">
  <img src="https://cdn.simpleicons.org/bitcoin/F7931A" alt="Bitcoin" width="96" height="96">
</p>

<h1 align="center">btc-monitor</h1>

<p align="center">
  Monitor de criptomoedas orientado a eventos, com <b>Apache Kafka</b> e <b>Spring Boot</b>.<br>
  Avisa no <b>Telegram</b> quando uma moeda se move forte e manda, às 21h, um <b>resumo do dia escrito por IA</b>.
</p>

<p align="center">
  <a href="https://github.com/cauacouto/btc-monitor/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/cauacouto/btc-monitor/ci.yml?branch=main&style=for-the-badge&logo=githubactions&logoColor=white&label=CI" alt="CI"></a>
  <img src="https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Fapi.coingecko.com%2Fapi%2Fv3%2Fsimple%2Fprice%3Fids%3Dbitcoin%26vs_currencies%3Dusd&query=%24.bitcoin.usd&prefix=%24&label=BTC%2FUSD&logo=bitcoin&logoColor=white&color=F7931A&style=for-the-badge&cacheSeconds=3600" alt="Preço do BTC">
  <img src="https://img.shields.io/github/last-commit/cauacouto/btc-monitor?style=for-the-badge&logo=git&logoColor=white" alt="Último commit">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Java-21-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21">
  <img src="https://img.shields.io/badge/Spring%20Boot-4.2.0-6DB33F?style=for-the-badge&logo=springboot&logoColor=white" alt="Spring Boot 4.2.0">
  <img src="https://img.shields.io/badge/Apache%20Kafka-4.2%20KRaft-231F20?style=for-the-badge&logo=apachekafka&logoColor=white" alt="Apache Kafka">
  <img src="https://img.shields.io/badge/PostgreSQL-17-4169E1?style=for-the-badge&logo=postgresql&logoColor=white" alt="PostgreSQL 17">
  <img src="https://img.shields.io/badge/Flyway-CC0200?style=for-the-badge&logo=flyway&logoColor=white" alt="Flyway">
  <img src="https://img.shields.io/badge/Docker%20Compose-2496ED?style=for-the-badge&logo=docker&logoColor=white" alt="Docker Compose">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Telegram%20Bot-26A5E4?style=for-the-badge&logo=telegram&logoColor=white" alt="Telegram Bot">
  <img src="https://img.shields.io/badge/IA-gpt--oss%20via%20Groq-F55036?style=for-the-badge" alt="IA gpt-oss via Groq">
  <img src="https://img.shields.io/badge/Binance%20API-F0B90B?style=for-the-badge&logo=binance&logoColor=black" alt="Binance API">
  <img src="https://img.shields.io/badge/Doppler-segredos-3391FF?style=for-the-badge" alt="Doppler">
  <img src="https://img.shields.io/badge/Oracle%20Cloud-Always%20Free-F80000?style=for-the-badge&logo=oracle&logoColor=white" alt="Oracle Cloud Always Free">
  <img src="https://img.shields.io/badge/Trivy-seguran%C3%A7a-1904DA?style=for-the-badge" alt="Trivy">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/OpenTelemetry-000000?style=for-the-badge&logo=opentelemetry&logoColor=white" alt="OpenTelemetry">
  <img src="https://img.shields.io/badge/Jaeger-66CFE3?style=for-the-badge&logo=jaeger&logoColor=black" alt="Jaeger">
  <img src="https://img.shields.io/badge/Prometheus-E6522C?style=for-the-badge&logo=prometheus&logoColor=white" alt="Prometheus">
  <img src="https://img.shields.io/badge/Loki-F46800?style=for-the-badge&logo=grafana&logoColor=white" alt="Loki">
  <img src="https://img.shields.io/badge/Grafana-F46800?style=for-the-badge&logo=grafana&logoColor=white" alt="Grafana">
</p>

---

A cada 30 segundos a aplicação consulta na Binance o preço de várias moedas (BTC, ETH, SOL, BNB e XRP por padrão) e publica cada leitura no Kafka. A partir desse fluxo:

- 📈 📉 **Alertas em tempo real:** quando uma moeda sobe ou cai além do próprio limiar em 1 hora (BTC e BNB 2%, ETH 2,5%, SOL e XRP 4%) ou num movimento lento de 4 horas, o bot avisa no Telegram. Para não poluir o canal, a mesma moeda não repete o aviso por 4 h (SOL e XRP 6 h), a não ser que a queda ou a alta acumulada dobre ("segue caindo: 4% no acumulado"), e as altcoins que só acompanham o BTC ficam quietas.
- 🎯 **Marcos de preço:** avisa quando uma moeda cruza um número redondo (BTC a cada 2.000, ETH 100, SOL 10, BNB 50, XRP 0,10), sem repetir o mesmo marco em 24 h nem o que o alerta já disse.
- 🗓️ **Resumo da semana no domingo às 10h (Brasília):** o cartão das 5 moedas com a semana até sábado às 21h, melhor e pior moeda, quantos alertas e marcos saíram e uma análise curta da IA.
- ☀️ **Abertura do dia às 9h (Brasília):** preço das moedas, variação desde as 21h, alertas da madrugada e uma frase da IA, todo dia, inclusive fim de semana.
- 📊 **Resumo diário às 21h (Brasília):** no fechamento do candle diário da Binance chega uma imagem com os números de cada moeda e uma análise curta escrita por IA (gpt-oss).
- 🔭 **Observabilidade:** cada coleta vira um trace que atravessa o Kafka até o Telegram (Jaeger), com métricas de negócio, logs ligados aos traces e alertas de operação no Grafana.
- 💸 **Custo zero:** roda numa VM *Always Free* da Oracle, com provedores de IA gratuitos e roteamento entre eles se um cair.

> Projeto de estudo e portfólio. Não é recomendação de investimento.

<table>
<tr>
<td width="55%"><img src="docs/img/resumo-exemplo.png" alt="Exemplo da imagem do resumo diário"><br><sub>Imagem do resumo diário (exemplo com dados fictícios)</sub></td>
<td>

**Alerta**
```
📉 BTCUSDT caiu 3,12% em 1 h
Máx. da janela: US$ 91.500,00 → agora: US$ 88.645,20
07/12 14:32 (Brasília)
```

**Legenda do resumo**
```
📊 Resumo do dia 06/12/2026

No período analisado, a SOL foi a moeda
que mais se destacou, registrando alta de
+8,09% e amplitude de 11,52%...

Resumo automático gerado por IA a partir
de dados da Binance. Não é recomendação
de investimento.
```
</td>
</tr>
</table>

## Arquitetura

```mermaid
flowchart LR
    B["Binance API"] -->|"ticker 24h a cada 30 s"| S["ColetaService"]
    S -->|"PrecoColetado"| T1[("btc.precos")]
    T1 --> A["AnalisadorVariacao"]
    A -->|"VariacaoCalculada"| T2[("btc.variacoes")]
    T1 --> D["DetectorMovimento<br/>janelas de 1 h e 4 h"]
    D -->|"grava"| PG[("PostgreSQL")]
    D -->|"MovimentoRelevante"| T3[("btc.alertas")]
    T3 --> N["NotificadorTelegram"]
    N --> TG["Telegram"]
    T1 --> DM["DetectorMarco<br/>números redondos"]
    DM -->|"grava"| PG
    DM -->|"MarcoAtingido"| T4[("btc.marcos")]
    T4 --> NM["NotificadorMarco"]
    NM --> TG
    C["ResumoDiarioScheduler<br/>21h Brasília"] --> R["ResumoDiarioService"]
    B -.->|"candles 1d e 1h"| R
    PG -.->|"alertas do dia"| R
    R -->|"dados em JSON"| IA["RoteadorIA<br/>Groq, Cloudflare, OpenRouter"]
    IA -->|"análise"| R
    R -->|"imagem + texto"| TG
```

1. **Coleta:** um `@Scheduled` chama o `ColetaService`, que busca numa chamada só o ticker de todas as moedas e publica cada uma em `btc.precos`, com o símbolo como chave.
2. **Variação:** o `AnalisadorVariacao` compara cada preço com o anterior e publica `SUBIU`, `CAIU` ou `ESTAVEL` em `btc.variacoes`.
3. **Alerta:** o `DetectorMovimento` mantém por moeda uma janela deslizante de 4 horas. Quando o preço atual se afasta da mínima ou da máxima da última hora mais que o limiar da moeda (ou, se a hora não deu nada, das 4 horas mais que o limiar médio), grava o alerta no Postgres e publica em `btc.alertas`. O `NotificadorTelegram` consome o tópico e manda a mensagem.
   - **Marco de preço:** o `DetectorMarco` guarda o último preço de cada moeda e, quando ele cruza um múltiplo do degrau, grava em `marco` e publica em `btc.marcos` (o `NotificadorMarco` manda ao Telegram). O mesmo marco não sai de novo em 24 h, e nada sai se o alerta avisou a mesma moeda e direção na última hora.
4. **Resumo diário:** às 00:05 UTC o `ResumoDiarioService` busca o candle diário fechado e as 24 velas de 1 hora de cada moeda, junta os alertas do dia, desenha a imagem e pede a análise à IA. O resultado vai para o Telegram e fica gravado em `resumo_diario`.
5. **Abertura do dia:** às 12:00 UTC o `AberturaService` busca o candle diário aberto de cada moeda (abertura = 21h de Brasília, fechamento = agora), junta os alertas da madrugada e pede uma frase à IA. A mensagem vai para o Telegram e fica gravada em `publicacao`.
6. **Resumo da semana:** domingo às 13:00 UTC o `ResumoSemanalService` junta os 7 candles diários de cada moeda (até sábado às 21h de Brasília), as velas de 4 h para o gráfico e a contagem de alertas e marcos, pede a análise à IA e manda o mesmo cartão do resumo diário. Também fica gravado em `publicacao`.

### Regra do alerta

```
subida = (atual − mínima da janela) × 100 ÷ mínima     →  SUBIU se ≥ +limiar
queda  = (atual − máxima da janela) × 100 ÷ máxima     →  CAIU  se ≤ −limiar
(se as duas passarem do limiar, vale a maior em valor absoluto)
```

| moeda | limiar em 1 h | limiar em 4 h | cooldown |
|---|---|---|---|
| BTC, BNB | 2% | 5% | 4 h |
| ETH | 2,5% | 6% | 4 h |
| SOL, XRP | 4% | 10% | 6 h |

- **Janela de 4 h:** só é olhada quando a de 1 h não deu nada. Pega a subida ou queda lenta.
- **Cooldown por moeda e direção:** depois de um alerta, uma nova perna do mesmo tamanho não repete o aviso. Ele fica no banco, então sobrevive a um restart.
- **Reforço e acumulado:** dentro do cooldown, a moeda só alerta de novo se a variação da janela dobrar ou se o movimento acumulado desde o topo/fundo do alerta anterior dobrar (2% → 4% → 8%). Nesse caso a mensagem diz "segue caindo: 4,00% no acumulado".
- **Efeito manada:** até 60 min depois de um alerta do BTC (ou enquanto o BTC anda na mesma direção pelo menos 2/3 do limiar dele), uma altcoin só gera alerta novo se andar 1,5× o próprio limiar (ETH 3,75% em vez de 2,5%): só avisa quem se descolou do mercado.
- **Aquecimento:** ao subir, a janela é preenchida com 240 candles de 1 minuto da Binance. A aplicação não fica cega nas primeiras horas depois de um deploy.
- **Leitura atrasada** (mais de 2 min, como o acúmulo depois de a app ficar fora) alimenta a janela, mas nunca vira alerta. Alerta com mais de 30 min também não é enviado ao Telegram.

### Resumo diário com IA

- **Os números vêm do backend e a IA só escreve a análise.** A imagem mostra preço, variação, amplitude, volume e o gráfico das 24 horas, calculados pela aplicação. A IA recebe esses dados em JSON, com instrução de não inventar números, notícias ou causas e de não recomendar compra nem venda.
- **Roteador de provedores:** Groq → Cloudflare Workers AI → OpenRouter, todos no formato OpenAI. Modelo descontinuado (404), cota estourada (429), provedor fora do ar ou resposta vazia faz passar para o próximo. Provedor sem chave é pulado. Se nenhum responder, o resumo sai só com os números e o aviso *"Análise automática indisponível hoje"*.
- **Idempotente:** o resumo de um dia é enviado uma vez só. Às 00:05, 01:05, 02:05 e 03:05 UTC o agendador tenta de novo se a primeira rodada falhou (Binance ou Telegram fora do ar). Na subida, gera o resumo de ontem se ele não existir.
- **Uma mensagem só:** a imagem vai com o texto completo na legenda. Se o texto passar do limite do Telegram, a imagem e o texto saem em sequência. Se a imagem falhar, os números vão no texto.

## Observabilidade

```mermaid
flowchart LR
    APP["btc-monitor<br/>Spring Boot + OpenTelemetry"] -->|"OTLP"| COL["OpenTelemetry Collector"]
    COL -->|"traces"| J["Jaeger"]
    COL -->|"métricas"| P["Prometheus"]
    COL -->|"logs"| L["Loki"]
    J --> G["Grafana<br/>dashboard + alertas"]
    P --> G
    L --> G
    G -->|"alertas de operação"| TG["Telegram (bot de ops)"]
```

**Um trace atravessa o fluxo inteiro.** A observação do Kafka leva o contexto do trace no header das mensagens, então a coleta, os consumidores e a chamada ao Telegram aparecem juntos no Jaeger:

```
+0 ms      task scheduler.executar          coleta agendada
+11 ms     http get                         Binance
+395 ms    btc.precos send
+5563 ms   btc.precos process               DetectorMovimento
+5896 ms   btc.alertas send
+6078 ms   btc.alertas process              NotificadorTelegram
+6148 ms   http post .../bot***/sendMessage Telegram (token mascarado no span)
```

- **Métricas de negócio** (`Metricas`): coletas por resultado, preço por moeda, alertas e marcos de preço por moeda e direção, envios ao Telegram, chamadas de IA por provedor, resumo enviado, resumo pendente, abertura do dia e resumo da semana. Além delas: latência da Binance, tempo nos consumidores, lag do Kafka e JVM.
- **Logs** vão para o Loki com `trace_id` e `span_id`: no Grafana, do log de um erro se abre o trace dele, e do trace se abrem os logs.
- **Dashboard como código** (`observabilidade/grafana/dashboards`, gerado por `gerar_dashboard.py`) com mercado, fluxo, Kafka, Telegram, IA, JVM e logs.
- **Alertas de operação** provisionados no Grafana e enviados por um bot separado: coleta parada há 5 min, Telegram falhando, IA sem resposta, resumo do dia atrasado e consumidor Kafka atrasado.
- **Segurança:** o token do Telegram vai na URL da API, e a convenção de observação HTTP o mascara antes de chegar a spans e métricas. Isso foi conferido nos traces, nas métricas e nos logs.

A exportação vem **desligada por padrão** (`OTEL_ATIVO=false`): testes, CI e quem roda sem a stack não tentam exportar nada.

### Vigia de alertas

Um agente no PC acompanha os alertas de operação. A cada 5 minutos, `scripts/vigia_alertas.py` pergunta ao Grafana se há alerta novo. Se houver, ele cria um worktree a partir de `origin/main` e chama o Claude Code sem interface (`claude -p`, com as instruções de `scripts/vigia-alertas.prompt.md`). O agente investiga métricas, logs, traces e código:

- **a causa é código do repositório:** corrige, roda os testes e abre um PR (nunca faz merge nem push na `main`);
- **a causa é outra** (app desligado, Binance ou Telegram fora, segredo faltando): não mexe em nada e diz o que fazer.

O diagnóstico chega no bot de ops: `🔎 Coleta parada (dev) — desde 08/12 23:56 (Brasília)`, a causa e o link do PR ou o próximo passo. Cada disparo é tratado uma vez; se a regra resolver e voltar, conta como disparo novo. Os tokens do Telegram, da IA e do banco e a senha admin do Grafana não são repassados ao agente: em dev ele lê o Grafana como anônimo (Viewer) e em prd com um token de service account Viewer (`GRAFANA_VIGIA_TOKEN`). Ele só pode dar push da própria branch, e a `main` continua protegida no GitHub.

```powershell
# pré-requisitos: Claude Code e gh logados (winget install GitHub.cli; gh auth login), Doppler logado
.\scripts\instalar-vigia.ps1 -Ambiente dev -Agora   # registra no Agendador e roda uma vez
.\scripts\instalar-vigia.ps1 -Ambiente prd          # produção: túnel ssh -L 3001:localhost:3000 aberto
.\scripts\instalar-vigia.ps1 -Ambiente dev -Remover
```

Logs, estado e worktrees ficam em `%LOCALAPPDATA%\btc-monitor\vigia`. Testes: `python -m unittest discover -s scripts -p "test_*.py"` (também rodam no CI, no job de lint).

## Tópicos e eventos

| Tópico | Partições | Chave | Valor | Consumidores |
|---|---|---|---|---|
| `btc.precos` | 3 | símbolo | `PrecoColetado` | `analisador-variacao`, `detector-movimento`, `detector-marco` |
| `btc.variacoes` | 3 | símbolo | `VariacaoCalculada` | — |
| `btc.alertas` | 3 | símbolo | `MovimentoRelevante` | `notificador-telegram` |
| `btc.marcos` | 3 | símbolo | `MarcoAtingido` | `notificador-marco` |

Os tópicos são criados pelo próprio código (`@Bean NewTopic`). Mensagem que não desserializa é registrada no log e pulada (`ErrorHandlingDeserializer` + `DefaultErrorHandler`), sem travar o consumidor.

<details>
<summary>Exemplos de mensagens</summary>

**`btc.precos`**
```json
{
  "simbolo": "BTCUSDT",
  "preco": 91500.10000000,
  "variacao24h": -1.20,
  "coletadoEm": "2026-12-07T17:32:00Z",
  "volume24h": 1850000000.00
}
```

**`btc.variacoes`**
```json
{
  "simbolo": "BTCUSDT",
  "precoAnterior": 91512.30000000,
  "precoAtual": 91500.10000000,
  "variacaoPercentual": -0.0133,
  "movimento": "CAIU",
  "calculadoEm": "2026-12-07T17:32:00Z"
}
```

**`btc.alertas`**
```json
{
  "alertaId": 42,
  "simbolo": "BTCUSDT",
  "direcao": "CAIU",
  "precoReferencia": 91500.00000000,
  "precoAtual": 88645.20000000,
  "variacaoPercentual": -3.1200,
  "janelaMinutos": 60,
  "detectadoEm": "2026-12-07T17:32:00Z"
}
```
</details>

## Stack

| Camada | Tecnologia |
|---|---|
| Linguagem | Java 21 |
| Framework | Spring Boot 4.1 (Spring for Apache Kafka, Spring Data JPA, `RestClient`) |
| Mensageria | Apache Kafka 4.2 em modo KRaft, um nó |
| Banco | PostgreSQL 17, migrations com Flyway, Hibernate em modo `validate` |
| Dados de mercado | Binance REST pública (`/api/v3/ticker/24hr` e `/api/v3/klines`) |
| Notificação | Telegram Bot API (`sendMessage` e `sendPhoto`) |
| IA | gpt-oss via Groq, Cloudflare Workers AI e OpenRouter (formato OpenAI) |
| Imagem do resumo | Java2D, sem biblioteca externa |
| Segredos | Doppler (`doppler run`): nenhum arquivo de segredo no disco |
| Testes | JUnit 5, AssertJ, Mockito, `MockRestServiceServer`, JaCoCo |
| Qualidade e segurança | GitHub Actions, Checkstyle, Trivy, Dependabot |
| Observabilidade | OpenTelemetry (starter do Spring Boot + appender Logback), Collector, Jaeger, Prometheus, Loki e Grafana |
| Deploy | Docker Compose numa VM ARM Oracle Cloud Always Free |

## Decisões técnicas

| Decisão | Motivo |
|---|---|
| Chave da mensagem = símbolo | mesma chave, mesma partição: as leituras de cada moeda chegam **em ordem** |
| Fato bruto × derivados em tópicos separados | regras novas (variação, alerta) leem o mesmo `btc.precos` sem mexer na coleta |
| `BigDecimal` com HALF_UP em preços e percentuais | `double` arredonda, e dinheiro parte sempre do texto da API |
| Regra do alerta numa classe pura (`RegraMovimento`) | testada sem Kafka, banco nem Spring |
| Cooldown consultado no banco, por moeda **e direção** | sobrevive a restart e evita o vai-e-volta SUBIU/CAIU num mercado agitado |
| IA só no resumo e na abertura, alertas determinísticos | alerta precisa ser imediato e previsível; IA é lenta e pode falhar |
| Números do backend, texto da IA | um número inventado pela IA nunca substitui o dado real |
| `resumo_diario` e `publicacao` gravados só depois do envio | falha de envio faz a próxima rodada tentar de novo; uma data nunca sai duas vezes |
| Token do Telegram mascarado em toda exceção | o token vai na URL, e a exceção do `RestClient` cita a URL |
| Corpo do Telegram em buffer, com `Content-Length` | o upload *chunked* da foto com legenda longa tinha a conexão resetada |
| `Clock` injetado em tudo que depende de horário | janela, cooldown e "ontem" ficam testáveis |
| Observação do Kafka ligada nos templates e listeners | o trace segue no header da mensagem e o fluxo assíncrono vira um trace só |
| OTLP para um Collector, e não direto para cada backend | a app fala um protocolo só; trocar Jaeger, Prometheus ou Loki é mudar o YAML do Collector |
| Jaeger 2.20 | última versão com a API HTTP v1 que o datasource Jaeger do Grafana 13 usa (a 2.21 removeu) |
| Um `KafkaTemplate` e uma factory de consumer por evento | o compilador impede publicar o objeto errado no tópico errado |

## Como rodar

### Pré-requisitos
- JDK 21
- Docker com Docker Compose
- Opcional: [CLI do Doppler](https://docs.doppler.com/docs/install-cli), para ler os segredos de dev

### 1. Subir Kafka, Kafka UI e PostgreSQL
```bash
docker compose up -d
```
- Kafka: `localhost:9092`
- Kafka UI: http://localhost:8081
- PostgreSQL: `localhost:5432`, banco `btc_monitor` (usuário e senha `postgres`, só em dev)

As portas ficam presas a `127.0.0.1`: outra máquina da mesma rede não alcança o banco de dev. O Flyway cria as tabelas na primeira subida da aplicação.

### 2. Segredos

Sem nenhum segredo a aplicação já roda e coleta preços, com o Telegram desligado e o resumo sem IA.
Para ligar tudo:

**Com Doppler (recomendado)**
```bash
doppler setup --project cryptobot --config dev
doppler run -- ./mvnw spring-boot:run          # PowerShell: doppler run -- .\mvnw.cmd spring-boot:run
```

**Sem Doppler:** copie o `.env.example` para `.env` e preencha. A aplicação lê o `.env` sozinha (`spring.config.import`), e ele está no `.gitignore`.

| Variável | Obrigatória | Para quê |
|---|---|---|
| `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID` | para alertas e resumo | bot do @BotFather e o chat que recebe as mensagens. Fora de produção use um bot de dev: o de produção (@Cryptooiabot) só publica com `AMBIENTE=prd` |
| `GROQ_API_KEY` | não | primeiro provedor de IA |
| `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_TOKEN` | não | segundo provedor de IA |
| `OPENROUTER_API_KEY` | não | terceiro provedor de IA |
| `GROQ_MODELO`, `CLOUDFLARE_MODELO`, `OPENROUTER_MODELO` | não | troca o modelo sem mudar código |
| `DB_URL`, `DB_USER`, `DB_PASSWORD`, `KAFKA_HOST` | não em dev | os padrões batem com o `docker-compose.yml` |
| `BINANCE_BASE_URL` | não | `https://data-api.binance.vision` se a Binance bloquear o IP |

Opcional que não vai usar: **não cadastre vazio**. Um valor vazio substitui o padrão do `application.properties`.

### 3. Observabilidade (opcional)
```bash
docker compose --profile observabilidade up -d                   # Collector, Jaeger, Prometheus, Loki e Grafana
OTEL_ATIVO=true doppler run -- ./mvnw spring-boot:run            # PowerShell: $env:OTEL_ATIVO="true"; doppler run -- .\mvnw.cmd spring-boot:run
```
- Grafana: http://localhost:3000 (anônimo só vê; `admin`/`admin` edita)
- Jaeger: http://localhost:16686
- Prometheus: http://localhost:9090

### 4. O que aparece no log
```
janela de BTCUSDT aquecida com 59 candles de 1 min
preço coletado: PrecoColetado[simbolo=BTCUSDT, preco=91500.10000000, ...]
movimento relevante: SOLUSDT SUBIU 4.2100% em 60 min (ref 140.25000000 → 146.15000000)
alerta 8 de SOLUSDT enviado ao Telegram
IA: resposta de groq (openai/gpt-oss-120b), 364 caracteres
resumo de 2026-12-07 enviado (5 moedas, 3 alertas, IA: groq/openai/gpt-oss-120b)
```

### Configuração

| Propriedade | Padrão | Descrição |
|---|---|---|
| `btc.coleta.simbolos` | `BTCUSDT,ETHUSDT,SOLUSDT,BNBUSDT,XRPUSDT` | pares consultados (uma chamada para todos) |
| `btc.coleta.intervalo` | `30000` | intervalo entre coletas, em ms |
| `btc.analise.limiar-estavel` | `0.01` | variação mínima, em %, para não ser `ESTAVEL` |
| `btc.alerta.janela-minutos` | `60` | janela curta |
| `btc.alerta.janela-media-minutos` | `240` | janela média, olhada só quando a curta não deu nada |
| `btc.alerta.moedas.<SÍMBOLO>.limiar` / `.limiar-medio` / `.cooldown-minutos` | BTC `2.0` / `5.0` / `240` (ver tabela acima) | limiar de cada janela e cooldown da moeda; moeda coletada sem regra impede a subida |
| `btc.alerta.multiplicador-reforco` | `2` | dentro do cooldown, só alerta de novo se a variação (da janela ou acumulada) multiplicar por isso |
| `btc.alerta.manada.lider` / `.minutos` / `.multiplicador` | `BTCUSDT` / `60` / `1.5` | depois de um alerta do líder, as outras moedas precisam de N vezes o limiar (minutos ≥ janela curta) |
| `btc.alerta.atraso-maximo-segundos` | `120` | leitura mais velha que isso não gera alerta (nem marco) |
| `btc.marco.degraus.<SÍMBOLO>` | BTC `2000`, ETH `100`, SOL `10`, BNB `50`, XRP `0.10` | intervalo entre marcos de cada moeda; sem degrau, sem marco |
| `btc.marco.repeticao-horas` | `24` | o mesmo marco não é anunciado de novo antes disso |
| `telegram.enabled` | `true` | desliga o envio de propósito |
| `telegram.idade-maxima-alerta-minutos` | `30` | alerta mais velho que isso não é enviado |
| `ia.provedores[n].*` | Groq, Cloudflare, OpenRouter | ordem, URL, chave e modelo de cada provedor |
| `ia.timeout-segundos` / `ia.max-tokens` | `30` / `2000` | limites de cada chamada à IA |
| `resumo.cron` | `0 5 0-3 * * *` (UTC) | quando tentar o resumo do dia que fechou |
| `resumo.gerar-na-subida` | `true` | gera o resumo de ontem na subida se faltar |
| `semanal.cron` | `0 0,15,30 13 * * SUN` (UTC) | quando tentar o resumo da semana (domingo 10h de Brasília); só publica entre 13:00 e 14:00 UTC de domingo |
| `abertura.cron` | `0 0,15,30 12 * * *` (UTC) | quando tentar a abertura do dia (9h de Brasília); só publica entre 12:00 e 13:00 UTC |
| `btc.topicos.*` | `btc.precos`, `btc.variacoes`, `btc.alertas`, `btc.marcos` | nomes dos tópicos |
| `OTEL_ATIVO` (env) | `false` | liga a exportação de traces, métricas e logs |
| `OTEL_ENDPOINT` (env) | `http://localhost:4318` | endereço OTLP/HTTP do Collector |
| `AMBIENTE` (env) | `dev` | vira `deployment.environment.name` nos sinais e ativa a trava do Telegram: com `prd` só o bot de produção publica; com qualquer outro valor, ele é recusado e a app não sobe |
| `telegram.bot-producao` | `Cryptooiabot` | @ do bot de produção que a trava confere no `getMe` (fixo no código, sem variável de ambiente) |

## Testes e qualidade

```bash
./mvnw verify                                                 # lint + unitários + cobertura mínima
./mvnw test -Dgroups=integracao -Dtestes.excluidos=nenhum     # integração: precisa do docker compose up
doppler run -- ./mvnw test -Dtest=ProvedoresIaManualIT        # chama os provedores de IA de verdade
```

Todo pull request passa por quatro **quality gates**, e a `main` só aceita merge com os quatro verdes:

| Gate | O que barra |
|---|---|
| **Lint (Checkstyle)** | qualquer violação: nomes, imports, `catch` vazio, `if` sem chaves, espaçamento, linha longa |
| **Testes unitários e cobertura** | teste falhando, ou cobertura das regras de negócio abaixo de **80% das linhas e 70% dos ramos** (JaCoCo) |
| **Integração** | a aplicação inteira não sobe contra Postgres e Kafka reais (service containers do Actions): migrations, entidades e ligação dos beans |
| **Segurança (Trivy)** | vulnerabilidade HIGH/CRITICAL com correção disponível nas bibliotecas do jar, ou segredo no código. O `trivy-secret.yaml` cobre os formatos de token do Telegram, Groq e OpenRouter. Os achados aparecem como anotação no PR |

Além disso: Dependabot (atualizações e correções de segurança), *push protection* de segredos do GitHub e uma regra que impede *force push* e exclusão da `main`.

## Deploy

Produção roda com `docker-compose.prod.yml` numa VM, em dois modos:

- **completo**, numa VM ARM **Oracle Cloud Always Free** de 8 GB, com toda a observabilidade: [docs/deploy-oracle.md](docs/deploy-oracle.md);
- **enxuto** (padrão), só app, Kafka e Postgres em ~1,1 GB, para uma **AWS t4g.small** de 2 GB no plano gratuito: [docs/deploy-aws.md](docs/deploy-aws.md).

Nos dois:

- nenhuma porta aberta para a internet além do SSH; a aplicação só faz conexões de saída;
- Kafka e Postgres só na rede interna do compose, com dados em volume;
- segredos injetados pelo Doppler no deploy (`./scripts/deploy.sh`), sem arquivo de segredo na VM;
- imagem multi-stage, multi-arquitetura, sem root, com as fontes para desenhar a imagem do resumo;
- no modo completo, observabilidade na mesma VM, com Grafana e Jaeger acessados só por túnel SSH;
- deploy automático: a VM sobe sozinha cada merge na `main` com CI verde e avisa no bot de ops (timer systemd que consulta o GitHub; o GitHub não tem acesso à VM).

Passo a passo, operação e riscos conhecidos: **[Oracle](docs/deploy-oracle.md)** e **[AWS](docs/deploy-aws.md)**.

## Estrutura

```
src/main/java/com/example/bc_monitor
├── client      BinanceClient, TelegramClient, ia/ (ClienteChatCompletions)
├── config      Kafka (producers, consumers, tópicos), Clock, @ConfigurationProperties e ObservabilidadeConfig
├── consumer    AnalisadorVariacao, DetectorMovimento, NotificadorTelegram
├── dto         eventos (PrecoColetado, VariacaoCalculada, MovimentoRelevante) e DTOs das APIs
├── entity      Alerta, ResumoDiario
├── enums       Movimento
├── producer    PrecoProducer, VariacaoProducer, AlertaProducer
├── repository  AlertaRepository, ResumoDiarioRepository
├── scheduler   coleta e resumo diário
└── service     ColetaService, RegraMovimento, RoteadorIA, ResumoDiarioService,
                MensagemAlerta, MensagemResumo, GraficoResumo, Metricas

observabilidade/   Collector, Prometheus, Loki e Grafana (datasources, dashboard e alertas como código)
scripts/           deploy.sh, deploy automático (deploy_automatico.py e instalador) e o vigia de alertas
deploy/systemd/    units do timer do deploy automático
```

## Roadmap

- [x] **Fase 1:** infraestrutura com Docker Compose (Kafka KRaft + Kafka UI) e tópicos como código
- [x] **Fase 2:** coleta na Binance, com client, service, scheduler e tratamento de falhas
- [x] **Fase 3:** publicação em `btc.precos`
- [x] **Fase 4:** análise de variação e publicação em `btc.variacoes`
- [x] **Fase 5:** persistência com PostgreSQL, JPA e Flyway
- [x] **Fase 6:** testes unitários e de integração no CI, com quality gates
- [x] **Fase 7:** alertas no Telegram, resumo diário com IA e deploy na Oracle com Doppler
- [x] **Fase 8:** observabilidade com OpenTelemetry, Jaeger, Prometheus, Loki e Grafana

Depois: API REST (`GET /alertas`, `GET /resumos`), WebSocket da Binance no lugar do polling e CodeQL no CI.
