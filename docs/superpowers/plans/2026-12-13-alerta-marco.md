# Alerta de marco de preço — Plano de implementação

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** avisar no canal quando uma moeda cruza um múltiplo do seu degrau ("🎯 BTC passou de US$ 48.000 ▲"), sem repetir o mesmo marco em 24 h nem o que o alerta de 2% já disse.

**Architecture:** mesmo caminho do alerta de 2%: `DetectorMarco` (grupo `detector-marco` em `btc.precos`) usa a regra pura `RegraMarco`, grava em `marco` (Flyway V3) e publica `MarcoAtingido` em `btc.marcos`; `NotificadorMarco` manda ao Telegram com as proteções do `NotificadorTelegram`.

**Tech Stack:** Java 21, Spring Boot 4.2, Spring Kafka, Spring Data JPA, Flyway, JUnit 5 + Mockito + AssertJ, Micrometer.

**Spec:** `docs/superpowers/specs/2026-12-13-alerta-marco-design.md`

## Global Constraints

- Degraus: `BTCUSDT=1000`, `ETHUSDT=50`, `SOLUSDT=5`, `BNBUSDT=25`, `XRPUSDT=0.05` (`btc.marco.degraus.<SIMBOLO>`); moeda sem degrau é ignorada.
- Mesmo marco (moeda + valor) não é anunciado de novo por 24 h em nenhuma direção (`btc.marco.repeticao-horas=24`).
- Marco não sai se houve `alerta` da mesma moeda e direção nos últimos 60 min (usar `AlertaProperties.janela()`).
- Primeira leitura de cada moeda após a subida só registra o preço; nada é anunciado.
- Leitura fora de ordem/repetida é ignorada; leitura mais velha que `btc.alerta.atraso-maximo-segundos` atualiza o último preço mas nunca anuncia.
- Vários marcos cruzados numa leitura → só o mais distante do preço anterior.
- Subida = múltiplos em (anterior, atual]; queda = múltiplos em [atual, anterior).
- Notificador: descarta evento mais velho que `telegram.idade-maxima-alerta-minutos`; não reenvia marco com `notificado_em`.
- Métrica `btc.marcos` com tags `simbolo` e `direcao`.
- Textos, nomes e commits em português; commits com `-c user.name=cauacouto -c user.email=157544728+cauacouto@users.noreply.github.com`.

## Review Focus

1. Preço oscilando em volta de 48.000 (47.990 → 48.010 → 47.995 → 48.020 em minutos): um aviso só em 24 h → teste `naoRepeteOMesmoMarcoEm24h` (Task 3).
2. Deploy no meio do dia: a primeira leitura depois da subida não anuncia o marco "entre o nada e o preço atual" → teste `primeiraLeituraSoRegistra` (Task 3).
3. Movimento brusco de 2,3% que dispara o alerta de 2% e cruza 48.000 no mesmo minuto: só o alerta de 2% sai → teste `naoRepeteOAlertaDe2PorCento` (Task 3).
4. Preço caindo exatamente em cima do marco (anterior 47.990, atual 48.000) e depois saindo (48.000 → 48.010): anuncia uma vez, na chegada → teste `precoExatamenteNoMarco` (Task 1).
5. XRP com degrau 0,05 e preços como 0,7999 → 0,8001: o marco é `0.80` e a mensagem mostra `US$ 0,80` → testes `degrauDecimal` (Task 1) e `valorDoMarcoSemCasasOuComDuas` (Task 4).

---

### Task 1: Regra pura e configuração

**Files:**
- Create: `src/main/java/com/example/bc_monitor/config/MarcoProperties.java`
- Create: `src/main/java/com/example/bc_monitor/service/RegraMarco.java`
- Test: `src/test/java/com/example/bc_monitor/service/RegraMarcoTest.java`
- Modify: `src/main/resources/application.properties`

**Interfaces:**
- Produces: `@ConfigurationProperties("btc.marco") record MarcoProperties(Map<String, BigDecimal> degraus, int repeticaoHoras)` com `Duration repeticao()` e validação no construtor compacto (degraus não nulos e > 0; `repeticaoHoras > 0`); `final class RegraMarco` com `static Optional<BigDecimal> cruzado(BigDecimal anterior, BigDecimal atual, BigDecimal degrau)` — o múltiplo mais distante cruzado, ou vazio.

- [ ] **Step 1: Testes que falham**

```java
@Test void subidaCruzaUmMarco()          // cruzado(47990, 48010, 1000) == 48000
@Test void quedaCruzaUmMarco()           // cruzado(48010, 47990, 1000) == 48000
@Test void varioMarcosPegaOMaisDistante() // cruzado(47900, 50100, 1000) == 50000; cruzado(50100, 47900, 1000) == 48000
@Test void semCruzamento()               // cruzado(48100, 48900, 1000) vazio; cruzado(48100, 48100, 1000) vazio
@Test void precoExatamenteNoMarco()      // cruzado(47990, 48000, 1000) == 48000; cruzado(48000, 48010, 1000) vazio; cruzado(48010, 48000, 1000) == 48000
@Test void degrauDecimal()               // cruzado(0.7999, 0.8001, 0.05) == 0.80 (compareTo)
@Test void propriedadesRejeitamDegrauInvalido() // degrau 0 ou negativo → IllegalArgumentException; repeticaoHoras 0 → IllegalArgumentException
```

- [ ] **Step 2: Rodar** `./mvnw -q -ntp -Djacoco.skip -Dcheckstyle.skip test -Dtest=RegraMarcoTest` → FAIL (classes não existem).

- [ ] **Step 3: Implementar.** Subida: maior `k·degrau ≤ atual` com `k·degrau > anterior` → `floor(atual/degrau)·degrau` se `> anterior`. Queda: menor `k·degrau ≥ atual` com `k·degrau < anterior` → `ceil(atual/degrau)·degrau` se `< anterior`. Usar `BigDecimal.divide(degrau, 0, RoundingMode.FLOOR/CEILING)`; resultado com `stripTrailingZeros` não é exigido (testes comparam com `isEqualByComparingTo`). Acrescentar ao `application.properties`, depois do bloco `btc.alerta.*`:

```properties
# marcos de preço: avisa quando a moeda cruza um múltiplo do degrau (~1 por moeda por dia)
btc.marco.degraus.BTCUSDT=1000
btc.marco.degraus.ETHUSDT=50
btc.marco.degraus.SOLUSDT=5
btc.marco.degraus.BNBUSDT=25
btc.marco.degraus.XRPUSDT=0.05
btc.marco.repeticao-horas=24
```

- [ ] **Step 4: Rodar** de novo → PASS.

- [ ] **Step 5: Commit** `feat: regra do marco de preço`

---

### Task 2: Tabela, evento, tópico e configuração do Kafka

**Files:**
- Create: `src/main/resources/db/migration/V3__marco.sql`
- Create: `src/main/java/com/example/bc_monitor/entity/Marco.java`
- Create: `src/main/java/com/example/bc_monitor/repository/MarcoRepository.java`
- Create: `src/main/java/com/example/bc_monitor/dto/MarcoAtingido.java`
- Create: `src/main/java/com/example/bc_monitor/producer/MarcoProducer.java`
- Modify: `src/main/java/com/example/bc_monitor/repository/AlertaRepository.java`
- Modify: `src/main/java/com/example/bc_monitor/config/TopicConfig.java`, `ProducerKafkaConfig.java`, `ConsumerKafkaConfig.java`
- Modify: `src/main/resources/application.properties` (`btc.topicos.marcos=btc.marcos`)
- Modify: `src/test/java/com/example/bc_monitor/BcMonitorApplicationTests.java`

**Interfaces:**
- Produces:
  - `Marco(String simbolo, BigDecimal valor, Movimento direcao, BigDecimal precoAtual, Instant detectadoEm)` (JPA como `Alerta`: `@Enumerated(STRING)`, getters Lombok, `void marcarNotificado(Instant)`, `getNotificadoEm()`).
  - `MarcoRepository extends JpaRepository<Marco, Long>` com `boolean existsBySimboloAndValorAndDetectadoEmAfter(String simbolo, BigDecimal valor, Instant desde)`.
  - `AlertaRepository`: `boolean existsBySimboloAndDirecaoAndDetectadoEmAfter(String simbolo, Movimento direcao, Instant desde)`.
  - `record MarcoAtingido(Long marcoId, String simbolo, BigDecimal valor, Movimento direcao, BigDecimal precoAtual, Instant detectadoEm)`.
  - `MarcoProducer(KafkaTemplate<String, MarcoAtingido>, @Value("${btc.topicos.marcos}") String)` com `void publicar(MarcoAtingido)` (chave = símbolo; log de sucesso/erro como `AlertaProducer`).
  - Beans: `NewTopic topicoMarcos` (3 partições, 1 réplica), `producerFactoryMarco`/`kafkaTemplateMarco` (com observação), `marcoConsumerFactory` (`criarFactory(MarcoAtingido.class, "notificador-marco")`) e `marcoListenerContainerFactory` (mesmo error handler do `alertaListenerContainerFactory`).

- [ ] **Step 1: Teste de integração** — em `contextoSobeEOSchemaDoFlywayBateComAsEntidades`, injetar `MarcoRepository` e acrescentar:

```java
assertThat(marcoRepository.existsBySimboloAndValorAndDetectadoEmAfter("BTCUSDT", new BigDecimal("48000"),
        Instant.parse("2000-01-01T00:00:00Z"))).isFalse();
assertThat(alertaRepository.existsBySimboloAndDirecaoAndDetectadoEmAfter("BTCUSDT", Movimento.SUBIU,
        Instant.parse("2000-01-01T00:00:00Z"))).isFalse();
```

- [ ] **Step 2: Rodar** `./mvnw -q -ntp -Djacoco.skip test-compile` → FAIL (símbolos não existem).

- [ ] **Step 3: Implementar.** `V3__marco.sql`: tabela `marco` (`id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY`, `simbolo VARCHAR(20) NOT NULL`, `valor NUMERIC(20, 8) NOT NULL`, `direcao VARCHAR(10) NOT NULL CHECK (direcao IN ('SUBIU', 'CAIU'))`, `preco_atual NUMERIC(20, 8) NOT NULL`, `detectado_em TIMESTAMPTZ NOT NULL`, `notificado_em TIMESTAMPTZ`) e `CREATE INDEX idx_marco_simbolo_valor_detectado_em ON marco (simbolo, valor, detectado_em DESC)`, com comentário no topo. Demais itens conforme Interfaces, copiando o padrão dos vizinhos.

- [ ] **Step 4: Rodar** `./mvnw -q -ntp -Djacoco.skip test-compile` → exit 0; se o Docker estiver no ar, também `./mvnw -q -ntp test -Dgroups=integracao -Dtestes.excluidos=nenhum -Dtest=BcMonitorApplicationTests` → PASS (senão, fica para o job "Integração" do CI).

- [ ] **Step 5: Commit** `feat: tabela marco e tópico btc.marcos`

---

### Task 3: `DetectorMarco` e métrica

**Files:**
- Create: `src/main/java/com/example/bc_monitor/consumer/DetectorMarco.java`
- Modify: `src/main/java/com/example/bc_monitor/service/Metricas.java`
- Test: `src/test/java/com/example/bc_monitor/consumer/DetectorMarcoTest.java`

**Interfaces:**
- Consumes: Task 1 (`MarcoProperties`, `RegraMarco.cruzado`), Task 2 (`Marco`, `MarcoRepository`, `AlertaRepository.existsBySimboloAndDirecaoAndDetectadoEmAfter`, `MarcoAtingido`, `MarcoProducer.publicar`), `AlertaProperties.janela()` e `atrasoMaximo()`, `PrecoColetado`.
- Produces: `DetectorMarco(MarcoProperties, AlertaProperties, MarcoRepository, AlertaRepository, MarcoProducer, Clock, Metricas)` com `@KafkaListener(topics = "${btc.topicos.precos}", groupId = "detector-marco", properties = "auto.offset.reset=latest") public synchronized void analisar(PrecoColetado preco)`; `Metricas.marco(String simbolo, Movimento direcao)` → contador `btc.marcos{simbolo,direcao}`.

- [ ] **Step 1: Testes que falham** (relógio fixo `AGORA = 2026-12-14T15:00:00Z`; degraus `BTCUSDT=1000`; repetição 24 h; `AlertaProperties(60, 2.0, 60, 2, 120)`; `save` devolve o argumento)

```java
@Test void primeiraLeituraSoRegistra()           // 1 leitura 48010 → nada publicado, nada salvo
@Test void cruzamentoPublicaEGrava()             // 47990 (−60 s) → 48010: salva Marco(BTC, 48000, SUBIU, 48010, AGORA); publica MarcoAtingido com os mesmos dados; btc.marcos{BTCUSDT,SUBIU} == 1
@Test void naoRepeteOMesmoMarcoEm24h()           // existsBySimboloAndValorAndDetectadoEmAfter(BTC, 48000, AGORA−24h) → true: nada publicado
@Test void naoRepeteOAlertaDe2PorCento()         // existsBySimboloAndDirecaoAndDetectadoEmAfter(BTC, SUBIU, AGORA−60min) → true: nada publicado
@Test void leituraAtrasadaAtualizaMasNaoAnuncia() // 47990 (−10 min) → 48010 (−5 min, > 120 s): nada; depois 48020 (AGORA): nada (sem cruzamento desde 48010)
@Test void leituraForaDeOrdemEIgnorada()         // 47990 (AGORA) → 48010 (−30 s): nada publicado
@Test void moedaSemDegrauEIgnorada()             // DOGEUSDT 0.10 → 0.20: nada publicado, repositórios não consultados
```

Para `naoRepeteOMesmoMarcoEm24h` e `naoRepeteOAlertaDe2PorCento`, verificar com os argumentos exatos (`eq(AGORA.minus(Duration.ofHours(24)))` e `eq(AGORA.minus(Duration.ofMinutes(60)))`); o instante de referência é `coletadoEm` da leitura atual.

- [ ] **Step 2: Rodar** `./mvnw -q -ntp -Djacoco.skip -Dcheckstyle.skip test -Dtest=DetectorMarcoTest` → FAIL.

- [ ] **Step 3: Implementar.** Estado: `Map<String, PrecoColetado> ultimo`. Ordem em `analisar`: sem degrau → return; leitura não posterior à última → debug e return; guarda anterior, atualiza `ultimo`; sem anterior → return; atrasada (idade > `atrasoMaximo`) → return; `RegraMarco.cruzado` vazio → return; direção = SUBIU se atual > anterior, senão CAIU; regras (a) e (b) do spec consultando os repositórios com `coletadoEm − repeticao()` e `coletadoEm − janela()`; salva `Marco`, `metricas.marco`, log info, publica `MarcoAtingido`.

- [ ] **Step 4: Rodar** de novo → PASS.

- [ ] **Step 5: Commit** `feat: detector de marco de preço`

---

### Task 4: Mensagem, notificador e documentação

**Files:**
- Create: `src/main/java/com/example/bc_monitor/service/MensagemMarco.java`
- Create: `src/main/java/com/example/bc_monitor/consumer/NotificadorMarco.java`
- Test: `src/test/java/com/example/bc_monitor/service/MensagemMarcoTest.java`
- Test: `src/test/java/com/example/bc_monitor/consumer/NotificadorMarcoTest.java`
- Modify: `README.md`

**Interfaces:**
- Consumes: Task 2 (`MarcoAtingido`, `Marco`, `MarcoRepository`), `TelegramClient.ativo()/enviar(String)`, `TelegramProperties.idadeMaximaAlertaMinutos()`, `MensagemAlerta.preco`, `MensagemAlerta.BRASILIA`, `TelegramClient.escaparHtml`.
- Produces: `MensagemMarco.formatar(MarcoAtingido) : String`, `MensagemMarco.valor(BigDecimal) : String`; `NotificadorMarco(TelegramClient, MarcoRepository, Clock, TelegramProperties)` com `@KafkaListener(topics = "${btc.topicos.marcos}", groupId = "notificador-marco", containerFactory = "marcoListenerContainerFactory") public void notificar(MarcoAtingido evento)`.

Mensagem (HTML do Telegram):

```
🎯 <b>BTC</b> passou de US$ 48.000 ▲
Agora: US$ 48.012,40 · <i>14/12 15:32 (Brasília)</i>
```

Queda: `🎯 <b>ETH</b> voltou abaixo de US$ 1.450 ▼`.

- [ ] **Step 1: Testes que falham**

```java
// MensagemMarcoTest
@Test void subida()   // BTC 48000 SUBIU 48012.40 em 2026-12-14T18:32:00Z → contém "🎯 <b>BTC</b> passou de US$ 48.000 ▲", "Agora: US$ 48.012,40", "14/12 15:32 (Brasília)"
@Test void queda()    // ETH 1450 CAIU 1449.10 → contém "🎯 <b>ETH</b> voltou abaixo de US$ 1.450 ▼"
@Test void valorDoMarcoSemCasasOuComDuas() // valor(48000.00000000) == "US$ 48.000"; valor(0.80000000) == "US$ 0,80"; valor(57.5) == "US$ 57,50"
// NotificadorMarcoTest (como NotificadorTelegramTest)
@Test void enviaEMarcaNotificado()        // marco no banco sem notificado_em → enviar(texto de MensagemMarco); save com notificadoEm == AGORA
@Test void naoReenviaMarcoJaNotificado()
@Test void descartaEventoVelho()          // detectadoEm há 31 min, idade máxima 30 → não envia
@Test void telegramDesligadoNaoEnvia()
@Test void marcoForaDoBancoNaoEnvia()      // findById vazio → não envia
```

- [ ] **Step 2: Rodar** `./mvnw -q -ntp -Djacoco.skip -Dcheckstyle.skip test -Dtest='MensagemMarcoTest,NotificadorMarcoTest'` → FAIL.

- [ ] **Step 3: Implementar** `MensagemMarco` (`valor`: sem casas se o valor sem zeros à direita for inteiro, senão `MensagemAlerta.preco`) e `NotificadorMarco` (mesma sequência do `NotificadorTelegram`). README: linha na lista de funcionalidades ("🎯 Marcos de preço: avisa quando uma moeda cruza um número redondo — BTC a cada 1.000, ETH 50, SOL 5, BNB 25, XRP 0,05 — sem repetir o mesmo marco em 24 h"), item no fluxo (detector → `marco` → `btc.marcos` → notificador), `btc.marcos` na lista de tópicos, e linhas `btc.marco.degraus.*` e `btc.marco.repeticao-horas` na tabela de configuração.

- [ ] **Step 4: Rodar a suíte unitária e o lint**

Run: `./mvnw -q -ntp -Djacoco.skip test` e `./mvnw -q -ntp checkstyle:check`
Expected: exit 0 nos dois.

- [ ] **Step 5: Commit** `feat: notificação do marco de preço no Telegram`
