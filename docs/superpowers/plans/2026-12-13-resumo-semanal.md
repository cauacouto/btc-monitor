# Resumo da semana — Plano de implementação

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** todo domingo às 10h de Brasília, um cartão (imagem + legenda) com a semana das 5 moedas até sábado às 21h, melhor/pior moeda, contagem de alertas e marcos e uma análise curta da IA.

**Architecture:** reaproveita o cartão do resumo diário (`GraficoResumo`, agora com título/subtítulo/rodapé parametrizados), `ResumoMoeda` para os números da semana, `publicacao` (tipo novo `SEMANAL`) para não duplicar, e o padrão serviço idempotente + agendador com rodadas extras da abertura.

**Tech Stack:** Java 21, Spring Boot 4.2, Spring Data JPA, Java2D, JUnit 5 + Mockito + AssertJ, Micrometer.

**Spec:** `docs/superpowers/specs/2026-12-13-resumo-semanal-design.md`

## Global Constraints

- Agendamento: `semanal.cron=0 0,15,30 13 * * SUN`, `zone = "UTC"`; sem geração na subida.
- Só publica se `dia` for domingo e o relógio estiver em [13:00, 14:00) UTC desse dia.
- Semana: `inicio` = `dia` − 7 dias às 00:00 UTC, `fim` = `dia` às 00:00 UTC; rótulo "dd/MM a dd/MM" com `inicio` e `fim − 1 dia` (datas UTC).
- Por moeda: `buscarKlines(simbolo, "1d", inicio, 7)` — exatamente 7 candles, o primeiro com `abertoEm == inicio`, o último com `fechadoEm` antes de `fim`; senão a moeda fica de fora. Mini gráfico: `buscarKlines(simbolo, "4h", inicio, 42)` filtrado por `abertoEm < fim` (falha aqui não derruba a moeda: gráfico vazio).
- Números da semana: abertura do 1º candle, máxima das máximas, mínima das mínimas, fechamento do último, soma de `volumeQuote`.
- Contagens: alertas e marcos com `detectado_em` em [inicio, fim).
- Grava `publicacao(SEMANAL, dia, …)` só depois de enviar; Telegram desligado → nada.
- Métrica `btc.semanais{resultado}` com `Metricas.ENVIADO`, `SEM_DADOS`, `FALHA`.
- Textos, nomes e commits em português; commits com `-c user.name=cauacouto -c user.email=157544728+cauacouto@users.noreply.github.com`.

## Review Focus

1. Deploy no domingo às 10h05 depois de o resumo já ter saído às 10h00: a rodada das 10h15 não duplica → teste `naoPublicaDeNovoNaMesmaSemana` (Task 3).
2. Binance devolve só 6 candles (um dia faltando) ou o candle de sábado ainda aberto: a moeda fica de fora em vez de mostrar a semana errada → teste `semanaIncompletaDeixaAMoedaDeFora` (Task 3).
3. Agendador disparando num sábado (cron errado, relógio) ou às 15h de domingo: não publica → teste `foraDoDomingoOuDoHorarioNaoPublica` (Task 3).
4. Telegram recusa a imagem: vai só texto com os números de cada moeda → teste `imagemRecusadaVaiSoTexto` (Task 3).
5. Mudar o cartão para servir à semana não pode mudar o cartão do resumo diário → teste `cartaoDiarioNaoMuda` (Task 1).

---

### Task 1: Cartão parametrizado

**Files:**
- Modify: `src/main/java/com/example/bc_monitor/service/GraficoResumo.java`
- Test: `src/test/java/com/example/bc_monitor/service/GraficoResumoTest.java`

**Interfaces:**
- Produces: `public static byte[] desenhar(String titulo, String subtitulo, List<ResumoMoeda> moedas, String rotuloContagem, int contagem)`. O `desenhar(LocalDate dia, List<ResumoMoeda> moedas, int alertas)` existente passa a delegar com `"Resumo do mercado cripto"`, o subtítulo atual (`dd/MM/yyyy  ·  fechamento 21h (Brasília)  ·  Binance, cotação em USDT`) e `"Alertas no dia "`.

- [ ] **Step 1: Testes que falham**

```java
@Test void cartaoDiarioNaoMuda()        // desenhar(DIA, moedas, 3) tem os mesmos bytes de
                                        // desenhar("Resumo do mercado cripto", "07/12/2026  ·  fechamento 21h (Brasília)  ·  Binance, cotação em USDT", moedas, "Alertas no dia ", 3)
@Test void desenhaCartaoDaSemana()      // desenhar("Resumo da semana", "13/12 a 19/12  ·  até sábado 21h (Brasília)  ·  Binance, cotação em USDT", moedas, "Alertas na semana ", 12):
                                        // PNG válido, largura LARGURA, altura 190 + 5 × 150 + 110
```

- [ ] **Step 2: Rodar** `./mvnw -q -ntp -Djacoco.skip -Dcheckstyle.skip test -Dtest=GraficoResumoTest` → FAIL (método não existe).

- [ ] **Step 3: Implementar** a sobrecarga; `cabecalho` e `rodape` recebem os textos.

- [ ] **Step 4: Rodar** de novo → PASS (inclusive os 3 testes que já existiam).

- [ ] **Step 5: Commit** `refactor: cartão do resumo com título e rodapé parametrizados`

---

### Task 2: `MensagemSemanal`

**Files:**
- Create: `src/main/java/com/example/bc_monitor/service/MensagemSemanal.java`
- Test: `src/test/java/com/example/bc_monitor/service/MensagemSemanalTest.java`

**Interfaces:**
- Consumes: `ResumoMoeda` (`ticker()`, `variacaoPercentual()`, `amplitudePercentual()`, `fechamento()`, `volumeQuote()`), `MensagemResumo.percentualComSinal/percentual/volume/limparAnalise` (mesmo pacote), `MensagemAlerta.preco`, `TelegramClient.escaparHtml`.
- Produces:
  - `static final String SISTEMA` — analista em português do Brasil; recebe JSON da semana; responde 2 a 3 frases em texto corrido sobre a semana; só números do JSON; sem recomendação de investimento; sem títulos, listas, markdown ou emojis.
  - `static String dadosParaIa(LocalDate primeiroDia, LocalDate ultimoDia, List<ResumoMoeda> moedas, int alertas, int marcos)` — JSON com `"periodo"` (`"de sábado 21h a sábado 21h (Brasília)"`), datas e, por moeda, `moeda`, `variacao_semana_pct`, `amplitude_pct`, `volume_usdt`.
  - `static String mensagem(LocalDate primeiroDia, LocalDate ultimoDia, List<ResumoMoeda> moedas, int alertas, int marcos, String analise, boolean incluirNumeros)`.
  - `static String legendaImagem(LocalDate primeiroDia, LocalDate ultimoDia)` — `🗓️ <b>Resumo da semana</b> — dd/MM a dd/MM`.

Formato de `mensagem` (sem números):

```
🗓️ <b>Resumo da semana</b> — 13/12 a 19/12

🏆 Melhor: <b>SOL</b> +8,40%
📉 Pior: <b>XRP</b> −3,10%
🔔 12 alertas e 9 marcos de preço na semana

<análise escapada>

<i>Resumo automático gerado por IA a partir de dados da Binance. Não é recomendação de investimento.</i>
```

Com `incluirNumeros`, antes do 🏆 entra uma linha por moeda igual à do resumo diário (`🟢/🔴 <b>BTC</b> US$ … +x,xx%  (amplitude y,yy%)`). Sem análise: `<i>Análise automática indisponível nesta semana.</i>` e o rodapé `Resumo automático a partir de dados da Binance…`. Contagem no singular: `1 alerta`, `1 marco de preço`.

- [ ] **Step 1: Testes que falham**

```java
@Test void melhorEPiorDaSemana()      // SOL +8.40, BTC +1.20, XRP −3.10 → "🏆 Melhor: <b>SOL</b> +8,40%", "📉 Pior: <b>XRP</b> −3,10%", "— 13/12 a 19/12"
@Test void contagensNoPluralENoSingular() // (12, 9) → "🔔 12 alertas e 9 marcos de preço na semana"; (1, 1) → "🔔 1 alerta e 1 marco de preço na semana"
@Test void semAnaliseAvisa()           // analise null → contém "Análise automática indisponível nesta semana." e "Resumo automático a partir"
@Test void soTextoTrazOsNumeros()      // incluirNumeros → contém "<b>BTC</b> US$" e "(amplitude"; sem → não contém "(amplitude"
@Test void analiseSemMarkdownEEscapada() // "**Alta** <forte>" → contém "Alta &lt;forte&gt;", não contém "**"
@Test void dadosParaIaTrazemASemana()  // contém "\"moeda\":\"SOL\"", "\"variacao_semana_pct\":\"8.40\"", "\"alertas\":12", "\"marcos\":9"
```

- [ ] **Step 2: Rodar** `./mvnw -q -ntp -Djacoco.skip -Dcheckstyle.skip test -Dtest=MensagemSemanalTest` → FAIL.

- [ ] **Step 3: Implementar** reaproveitando os auxiliares do `MensagemResumo`.

- [ ] **Step 4: Rodar** de novo → PASS.

- [ ] **Step 5: Commit** `feat: mensagem do resumo da semana`

---

### Task 3: `ResumoSemanalService`, contagens e métrica

**Files:**
- Create: `src/main/java/com/example/bc_monitor/service/ResumoSemanalService.java`
- Modify: `src/main/java/com/example/bc_monitor/enums/TipoPublicacao.java` (`SEMANAL`)
- Modify: `src/main/java/com/example/bc_monitor/repository/AlertaRepository.java`, `MarcoRepository.java`
- Modify: `src/main/java/com/example/bc_monitor/service/Metricas.java`
- Modify: `src/test/java/com/example/bc_monitor/BcMonitorApplicationTests.java`
- Test: `src/test/java/com/example/bc_monitor/service/ResumoSemanalServiceTest.java`

**Interfaces:**
- Consumes: Task 1 (`GraficoResumo.desenhar(String, String, List, String, int)`), Task 2 (`MensagemSemanal.*`), `PublicacaoRepository.existsByTipoAndReferencia`, `Publicacao`, `BinanceClient.buscarKlines(String, String, Instant, int)`, `RoteadorIA.gerar`, `TelegramClient.ativo/enviar/enviarFoto/tamanhoVisivel/LIMITE_LEGENDA`, `TelegramRecusouException`.
- Produces:
  - `long countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(Instant inicio, Instant fim)` em `AlertaRepository` e em `MarcoRepository`.
  - `Metricas.semanal(String resultado)` → contador `btc.semanais{resultado}`.
  - `ResumoSemanalService(BinanceClient, AlertaRepository, MarcoRepository, PublicacaoRepository, RoteadorIA, TelegramClient, Clock, @Value("${btc.coleta.simbolos}") List<String>, Metricas)` com `LocalDate hoje()` e `synchronized boolean publicar(LocalDate dia)`.

- [ ] **Step 1: Testes que falham** (mocks como em `ResumoDiarioServiceTest`; `DIA = 2026-12-20` (domingo), relógio `2026-12-20T13:00:30Z`, `INICIO = 2026-12-13T00:00Z`, `FIM = 2026-12-20T00:00Z`; 7 candles diários e 42 de 4 h por moeda)

```java
@Test void publicaComImagemEGrava()            // enviarFoto(png não vazio, legenda com "Resumo da semana" e "13/12 a 19/12"); salva Publicacao(SEMANAL, DIA, legenda, provedor, modelo, AGORA); btc.semanais{enviado}==1
@Test void naoPublicaDeNovoNaMesmaSemana()     // existsByTipoAndReferencia(SEMANAL, DIA) → true: false, sem Binance/Telegram
@Test void foraDoDomingoOuDoHorarioNaoPublica() // sábado 2026-12-19 às 13:00:30Z; domingo 12:59:59Z; domingo 14:00:00Z → false, sem envio
@Test void telegramDesligadoNaoEnviaNemGrava()
@Test void semanaIncompletaDeixaAMoedaDeFora()  // BTC com 6 candles; ETH com o último candle fechando depois de FIM: nenhuma moeda → false, btc.semanais{sem_dados}==1
@Test void imagemRecusadaVaiSoTexto()           // enviarFoto lança TelegramRecusouException → enviar(texto com "(amplitude"), grava
@Test void falhaDoTelegramNaoGrava()            // enviarFoto lança TelegramIndisponivelException → propaga; save nunca
@Test void contaAlertasEMarcosDaSemana()        // counts (12, 9) com [INICIO, FIM) → legenda contém "12 alertas e 9 marcos"
```

Integração (`BcMonitorApplicationTests`): `assertThat(marcoRepository.countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(Instant.parse("1990-01-01T00:00:00Z"), Instant.parse("1990-01-02T00:00:00Z"))).isZero();` e o mesmo para `alertaRepository`.

- [ ] **Step 2: Rodar** `./mvnw -q -ntp -Djacoco.skip -Dcheckstyle.skip test -Dtest=ResumoSemanalServiceTest` → FAIL.

- [ ] **Step 3: Implementar.** Ordem em `publicar`: já existe → false; Telegram desligado → false; não é domingo ou fora de [13:00, 14:00) → false; coleta (regras de validade das Global Constraints; `RestClientException` numa moeda → pula); nenhuma → `semanal(SEM_DADOS)`, false; contagens; IA; envio como `ResumoDiarioService.enviar` (imagem com legenda completa se couber em `LIMITE_LEGENDA`, senão imagem com `legendaImagem` + texto; falha ao desenhar ou `TelegramRecusouException` → só texto com números); grava `Publicacao`; `semanal(ENVIADO)`; log; true.

- [ ] **Step 4: Rodar** de novo → PASS; `./mvnw -q -ntp -Djacoco.skip test-compile` compila o teste de integração.

- [ ] **Step 5: Commit** `feat: serviço do resumo da semana`

---

### Task 4: Agendador, configuração e documentação

**Files:**
- Create: `src/main/java/com/example/bc_monitor/scheduler/ResumoSemanalScheduler.java`
- Modify: `src/main/resources/application.properties`, `README.md`
- Test: `src/test/java/com/example/bc_monitor/scheduler/ResumoSemanalSchedulerTest.java`

**Interfaces:**
- Consumes: Task 3 (`ResumoSemanalService.publicar/hoje`, `Metricas.semanal`).
- Produces: `ResumoSemanalScheduler(ResumoSemanalService, Metricas)` com `@Scheduled(cron = "${semanal.cron}", zone = "UTC") void noHorario()`.

- [ ] **Step 1: Testes que falham**

```java
@Test void publicaOResumoDeHoje()        // hoje() → DIA; noHorario() chama publicar(DIA)
@Test void falhaViraMetricaENaoPropaga() // publicar lança RuntimeException → não lança; btc.semanais{falha}==1
```

- [ ] **Step 2: Rodar** `./mvnw -q -ntp -Djacoco.skip -Dcheckstyle.skip test -Dtest=ResumoSemanalSchedulerTest` → FAIL.

- [ ] **Step 3: Implementar** o agendador (como `AberturaScheduler`) e, depois de `abertura.cron`:

```properties
# resumo da semana: domingo 10h de Brasília; rodadas extras só agem se a primeira falhou
semanal.cron=0 0,15,30 13 * * SUN
```

README: linha na lista de funcionalidades ("🗓️ Resumo da semana no domingo às 10h: cartão com as 5 moedas, melhor e pior da semana, alertas e marcos, análise curta da IA"), item no fluxo, linha `semanal.cron` na tabela de configuração e `btc.semanais` na lista de métricas.

- [ ] **Step 4: Rodar a suíte unitária e o lint**

Run: `./mvnw -q -ntp -Djacoco.skip test` e `./mvnw -q -ntp checkstyle:check`
Expected: exit 0 nos dois.

- [ ] **Step 5: Commit** `feat: agenda o resumo da semana no domingo às 10h`
