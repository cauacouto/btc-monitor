# Abertura do dia às 9h — Plano de implementação

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** mensagem diária às 9h de Brasília no canal com o preço das 5 moedas, a variação desde as 21h, os alertas da madrugada e uma frase da IA.

**Architecture:** mesmo padrão do resumo das 21h: mensagem como lógica pura (`MensagemAbertura`), serviço idempotente (`AberturaService`) chamado por um agendador com rodadas extras, e uma tabela `publicacao` (Flyway V2) que marca o que já saiu.

**Tech Stack:** Java 21, Spring Boot 4.2, Spring Data JPA, Flyway, JUnit 5 + Mockito + AssertJ, Micrometer.

**Spec:** `docs/superpowers/specs/2026-12-13-abertura-do-dia-design.md`

## Global Constraints

- Envio às 12:00, 12:15 e 12:30 UTC: `abertura.cron=0 0,15,30 12 * * *`, `zone = "UTC"`.
- Só envia se o relógio estiver entre 12:00 (inclusive) e 13:00 (exclusive) UTC do dia de referência.
- Sem geração na subida do app.
- Referência de cada moeda: abertura do candle diário (`"1d"`) aberto às 00:00 UTC do dia; preço atual = fechamento desse candle.
- Variação: `(atual − abertura) × 100 ÷ abertura`, 4 casas, HALF_UP; exibida com 2 casas (`MensagemResumo.percentualComSinal`).
- Frase da IA: uma linha, no máximo 200 caracteres; sem resposta → mensagem sem a linha 🤖.
- Alertas da madrugada: `alerta.detectado_em` em [00:00 UTC do dia, agora); listar no máximo 3.
- Grava `publicacao` só depois de enviar. Telegram desligado → nem envia, nem grava.
- Métrica `btc.aberturas` com tag `resultado` = `enviado` | `sem_dados` | `falha` (constantes já existentes em `Metricas`).
- Textos, nomes e commits em português; commits com `-c user.name=cauacouto -c user.email=157544728+cauacouto@users.noreply.github.com`.

## Review Focus

1. Deploy/restart do app às 12:10 depois de a abertura já ter saído às 12:00: a rodada das 12:15 não pode duplicar → teste `naoPublicaDeNovoSeJaSaiu` (Task 3).
2. Telegram fora do ar às 12:00: não grava, para a rodada das 12:15 tentar de novo → teste `falhaDoTelegramNaoGravaETentaDepois` (Task 3).
3. Binance devolve o candle do dia anterior (ainda não virou) ou abertura zero: a moeda fica de fora em vez de mostrar variação errada → teste `ignoraCandleDeOutroDiaOuAberturaZero` (Task 3).
4. IA devolve texto longo, com várias linhas ou com `<`/`&`: vira uma linha, escapada, ≤ 200 caracteres → teste `fraseDaIaViraUmaLinhaCurtaEEscapada` (Task 2).
5. Madrugada agitada com 7 alertas: mensagem lista 3 e diz quantos faltam → teste `listaNoMaximoTresAlertas` (Task 2).

---

### Task 1: Tabela `publicacao` e repositório

**Files:**
- Create: `src/main/resources/db/migration/V2__publicacao.sql`
- Create: `src/main/java/com/example/bc_monitor/enums/TipoPublicacao.java`
- Create: `src/main/java/com/example/bc_monitor/entity/Publicacao.java`
- Create: `src/main/java/com/example/bc_monitor/repository/PublicacaoRepository.java`
- Modify: `src/test/java/com/example/bc_monitor/BcMonitorApplicationTests.java`

**Interfaces:**
- Produces: `enum TipoPublicacao { ABERTURA }`; `Publicacao(TipoPublicacao tipo, LocalDate referencia, String texto, String provedor, String modelo, Instant enviadoEm)` (JPA, `@Enumerated(EnumType.STRING)`, getters via Lombok como `ResumoDiario`); `PublicacaoRepository extends JpaRepository<Publicacao, Long>` com `boolean existsByTipoAndReferencia(TipoPublicacao tipo, LocalDate referencia)`.

- [ ] **Step 1: Teste de integração**

Em `contextoSobeEOSchemaDoFlywayBateComAsEntidades`, injete `PublicacaoRepository` e acrescente:

```java
assertThat(publicacaoRepository.existsByTipoAndReferencia(TipoPublicacao.ABERTURA, LocalDate.of(2000, 1, 1))).isFalse();
```

- [ ] **Step 2: Migração**

`V2__publicacao.sql`: tabela `publicacao` com `id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY`, `tipo VARCHAR(20) NOT NULL` (sem CHECK: o resumo semanal acrescenta valor sem migração), `referencia DATE NOT NULL`, `texto TEXT NOT NULL`, `provedor VARCHAR(50)`, `modelo VARCHAR(100)`, `enviado_em TIMESTAMPTZ NOT NULL`, `UNIQUE (tipo, referencia)`. Comentário no topo explicando que serve à abertura do dia e, depois, ao resumo semanal.

- [ ] **Step 3: Enum, entidade e repositório** conforme Interfaces.

- [ ] **Step 4: Rodar o teste de integração**

Run (com os contêineres de dev no ar): `./mvnw -q test -Dgroups=integracao -Dtestes.excluidos=nenhum -Dtest=BcMonitorApplicationTests`
Expected: PASS (Flyway aplica V2, `ddl-auto=validate` aceita a entidade). Se os contêineres não estiverem disponíveis, registre e confie no job "Integração" do CI.

- [ ] **Step 5: Commit** `feat: tabela publicacao para mensagens agendadas`

---

### Task 2: `MensagemAbertura` (texto da mensagem e da IA)

**Files:**
- Create: `src/main/java/com/example/bc_monitor/dto/AberturaMoeda.java`
- Create: `src/main/java/com/example/bc_monitor/service/MensagemAbertura.java`
- Test: `src/test/java/com/example/bc_monitor/service/MensagemAberturaTest.java`

**Interfaces:**
- Consumes: `MensagemAlerta.preco(BigDecimal)`, `MensagemAlerta.BRASILIA`, `MensagemResumo.percentualComSinal(BigDecimal)`, `TelegramClient.escaparHtml(String)`, entidade `Alerta`.
- Produces:
  - `record AberturaMoeda(String simbolo, BigDecimal abertura, BigDecimal atual)` com `BigDecimal variacaoPercentual()`.
  - `final class MensagemAbertura` com `static final String SISTEMA` (prompt), `static String dadosParaIa(LocalDate dia, List<AberturaMoeda> moedas, List<Alerta> alertas)` (JSON compacto como `MensagemResumo.dadosParaIa`), `static String mensagem(LocalDate dia, List<AberturaMoeda> moedas, List<Alerta> alertas, String fraseIa)` e `static String limparFrase(String frase)` (`null`/vazia → `null`).

Formato da mensagem (HTML do Telegram), uma moeda por linha, ticker sem `USDT`:

```
☀️ <b>Bom dia! Como o mercado amanheceu</b> — 14/12
<i>variação desde ontem às 21h</i>

<b>BTC</b> US$ 47.701,18 ▲ +0,80%
<b>ETH</b> US$ 1.452,30 ▼ −0,40%

🔔 Alertas da madrugada: nenhum
🤖 <frase>
```

Seta: ▲ se variação > 0, ▼ se < 0, `=` se zero. Com alertas: `🔔 Alertas da madrugada: 2` seguido de uma linha por alerta `• BTC subiu 2,15% às 03:12` (hora de Brasília); acima de 3, lista os 3 primeiros e `• e mais 4`.

- [ ] **Step 1: Testes que falham**

```java
@Test void variacaoDesdeAs21h()            // abertura 100, atual 100.805 → variacaoPercentual() == 0.8050
@Test void mensagemSemAlertasNemIa()       // contém "☀️ <b>Bom dia! Como o mercado amanheceu</b> — 14/12",
                                           // "<b>BTC</b> US$ 47.701,18 ▲ +0,80%", "<b>ETH</b> US$ 1.452,30 ▼ −0,40%",
                                           // "🔔 Alertas da madrugada: nenhum"; não contém "🤖"
@Test void variacaoZeroUsaIgual()          // abertura == atual → "= 0,00%"
@Test void listaNoMaximoTresAlertas()      // 7 alertas → "Alertas da madrugada: 7", 3 linhas "• ", "• e mais 4"
@Test void alertaMostraHoraDeBrasilia()    // BTC SUBIU 2.15 em 2026-12-14T06:12:00Z → "• BTC subiu 2,15% às 03:12"
@Test void fraseDaIaViraUmaLinhaCurtaEEscapada()
    // limparFrase("Alta <forte>\n& rápida " + "x".repeat(300)): sem "\n", contém "&lt;forte&gt;" e "&amp;"
    // depois de escapar na mensagem, tamanho visível da frase ≤ 200; limparFrase("  ") == null
@Test void dadosParaIaTrazemMoedasEAlertas() // JSON contém "\"moeda\":\"BTC\"", "\"variacao_pct\":\"0.80\"", "desde as 21h"
```

- [ ] **Step 2: Rodar** `./mvnw -q -Djacoco.skip test -Dtest=MensagemAberturaTest` → FAIL (classes não existem).

- [ ] **Step 3: Implementar** `AberturaMoeda` e `MensagemAbertura`. `limparFrase`: junta linhas com espaço, colapsa espaços, corta em 200 caracteres no último espaço e acrescenta `…`. O escape HTML acontece em `mensagem`, não em `limparFrase`. Prompt `SISTEMA`: analista em português do Brasil, recebe JSON da noite (21h → 9h), responde **uma frase** de até 200 caracteres sobre o clima do mercado na madrugada, sem recomendação de investimento, sem emojis, sem markdown, sem inventar números fora do JSON.

- [ ] **Step 4: Rodar** de novo → PASS.

- [ ] **Step 5: Commit** `feat: mensagem da abertura do dia`

---

### Task 3: `AberturaService` (idempotente) e métrica

**Files:**
- Create: `src/main/java/com/example/bc_monitor/service/AberturaService.java`
- Modify: `src/main/java/com/example/bc_monitor/service/Metricas.java`
- Test: `src/test/java/com/example/bc_monitor/service/AberturaServiceTest.java`

**Interfaces:**
- Consumes: Task 1 (`PublicacaoRepository`, `Publicacao`, `TipoPublicacao.ABERTURA`), Task 2 (`AberturaMoeda`, `MensagemAbertura`), `BinanceClient.buscarKlines(String, String, Instant, int)`, `AlertaRepository.findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(Instant, Instant)`, `RoteadorIA.gerar(String, String) : Optional<RespostaIA>`, `TelegramClient.ativo()`, `TelegramClient.enviar(String)`.
- Produces: `AberturaService(BinanceClient, AlertaRepository, PublicacaoRepository, RoteadorIA, TelegramClient, Clock, @Value("${btc.coleta.simbolos}") List<String>, Metricas)`; `LocalDate hoje()` (data UTC do relógio); `synchronized boolean publicar(LocalDate dia)` (true só se enviou agora). `Metricas.abertura(String resultado)` → contador `btc.aberturas` com tag `resultado`.

- [ ] **Step 1: Testes que falham** (mocks como em `ResumoDiarioServiceTest`; `DIA = 2026-12-14`, relógio em `2026-12-14T12:00:30Z` salvo indicação)

```java
@Test void publicaUmaVezComDadosAlertasEIa()     // envia 1x; salva Publicacao(ABERTURA, DIA, texto enviado, "groq", modelo); contador enviado == 1
@Test void naoPublicaDeNovoSeJaSaiu()            // existsByTipoAndReferencia → true: false, sem Binance/Telegram
@Test void foraDaJanelaNaoPublica()              // relógio 11:59:59Z e 13:00:00Z → false, sem envio
@Test void telegramDesligadoNaoEnviaNemGrava()
@Test void semIaSaiSemAFrase()                   // roteador → Optional.empty(): enviado não contém "🤖"; salva provedor null
@Test void ignoraCandleDeOutroDiaOuAberturaZero() // BTC com candle aberto em DIA−1, ETH com abertura 0: nenhuma moeda → false, contador sem_dados == 1, sem envio
@Test void falhaDoTelegramNaoGravaETentaDepois() // enviar lança TelegramIndisponivelException → propaga; save nunca chamado
@Test void falhaDaBinanceNumaMoedaNaoDerrubaAsOutras() // RestClientException no BTC → mensagem só com ETH
```

- [ ] **Step 2: Rodar** `./mvnw -q -Djacoco.skip test -Dtest=AberturaServiceTest` → FAIL.

- [ ] **Step 3: Implementar.** Ordem em `publicar`: já existe → false; Telegram desligado → false (log warn); fora de [12:00, 13:00) UTC do `dia` → false (log warn); coleta `buscarKlines(simbolo, "1d", inicioDoDia, 1)` aceitando só candle com `abertoEm == inicioDoDia` e `abertura > 0` (`RestClientException` → log warn e pula); nenhuma moeda → `metricas.abertura(SEM_DADOS)`, false; alertas de [inicioDoDia, agora); IA com `MensagemAbertura.SISTEMA`; `telegram.enviar(texto)`; salva `Publicacao`; `metricas.abertura(ENVIADO)`; log info; true.

- [ ] **Step 4: Rodar** de novo → PASS.

- [ ] **Step 5: Commit** `feat: serviço da abertura do dia`

---

### Task 4: Agendador, configuração e documentação

**Files:**
- Create: `src/main/java/com/example/bc_monitor/scheduler/AberturaScheduler.java`
- Modify: `src/main/resources/application.properties`
- Modify: `README.md`
- Test: `src/test/java/com/example/bc_monitor/scheduler/AberturaSchedulerTest.java`

**Interfaces:**
- Consumes: Task 3 (`AberturaService.publicar`, `hoje()`, `Metricas.abertura`).
- Produces: `AberturaScheduler(AberturaService, Metricas)` com `@Scheduled(cron = "${abertura.cron}", zone = "UTC") void noHorario()`.

- [ ] **Step 1: Testes que falham**

```java
@Test void publicaODiaDeHoje()          // service.hoje() → DIA; noHorario() chama publicar(DIA)
@Test void falhaViraMetricaENaoPropaga() // publicar lança RuntimeException → noHorario() não lança; btc.aberturas{resultado=falha} == 1
```

- [ ] **Step 2: Rodar** `./mvnw -q -Djacoco.skip test -Dtest=AberturaSchedulerTest` → FAIL.

- [ ] **Step 3: Implementar** o agendador (como `ResumoDiarioScheduler`, sem o evento de subida) e acrescentar ao `application.properties`, logo depois do bloco do resumo:

```properties
# abertura do dia: 9h de Brasília; rodadas extras só agem se a primeira falhou
abertura.cron=0 0,15,30 12 * * *
```

README: na lista de funcionalidades, uma linha "☀️ Abertura do dia: às 9h, preço das moedas, variação desde as 21h, alertas da madrugada e uma frase da IA"; na tabela de configuração, a linha de `abertura.cron`; no diagrama/descrição do fluxo, se houver menção ao resumo diário, citar a abertura ao lado.

- [ ] **Step 4: Rodar a suíte unitária inteira e o lint**

Run: `./mvnw -q -Djacoco.skip test` e `./mvnw -q checkstyle:check`
Expected: tudo verde.

- [ ] **Step 5: Commit** `feat: agenda a abertura do dia às 9h`
