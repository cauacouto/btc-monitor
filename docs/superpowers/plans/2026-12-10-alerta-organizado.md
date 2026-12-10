# Alerta organizado em linhas — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Reescrever o texto do alerta do Telegram no formato de 5 linhas aprovado (título com hashtag, variação, preço, referência da janela, horário).

**Architecture:** Só muda `MensagemAlerta.formatar` (lógica pura, sem Spring). `percentual` e `preco` continuam como estão, porque o resumo diário e o gráfico usam os dois.

**Tech Stack:** Java 21, JUnit 5, AssertJ.

**Spec:** `docs/superpowers/specs/2026-12-10-alerta-organizado-design.md`

## Global Constraints

- Formato exato (alta): `<b>Alerta de alta</b> · #BTC\n🟢 +4,2% em 60 min\nPreço: US$ 98.420,00\nMín. da janela: US$ 94.450,00\n<i>07/12 14:32 (Brasília)</i>`
- Queda: título `Alerta de queda`, emoji `🔴` (alta usa `🟢`), sinal `−` (U+2212, menos tipográfico), referência `Máx. da janela`.
- Variação: valor absoluto com **uma casa decimal**, `RoundingMode.HALF_UP`, vírgula decimal (pt-BR).
- Hashtag: símbolo sem o sufixo `USDT`; se tirar o sufixo deixar vazio, usa o símbolo inteiro. Sempre passa por `escaparHtml`.
- Não mudar `MensagemAlerta.percentual` nem `MensagemAlerta.preco`.

## Review Focus

- Variação que arredonda para cima na 1ª casa (`3.0503` → `+3,1%`; `2.45` → `+2,5%`): HALF_UP, nunca truncar.
- Símbolo sem `USDT` (ex.: `BTCBRL`) vira `#BTCBRL`, e o símbolo `USDT` sozinho vira `#USDT`, não `#`.
- Símbolo com `<`/`&` continua escapado (teste existente `escapaSimboloComCaracteresDeHtml`, ajustado ao novo formato).
- Queda usa o menos tipográfico `−`, não o hífen `-`.

---

### Task 1: Novo formato do alerta

**Files:**
- Modify: `src/main/java/com/example/bc_monitor/service/MensagemAlerta.java` (método `formatar` e o javadoc da classe)
- Modify: `README.md` (bloco **Alerta** de exemplo, perto do topo: trocar pelo novo formato, em texto puro, sem as tags HTML)
- Test: `src/test/java/com/example/bc_monitor/service/MensagemAlertaTest.java`

**Interfaces:**
- Consumes: `MovimentoRelevante` (sem mudança), `TelegramClient.escaparHtml`.
- Produces: `public static String formatar(MovimentoRelevante alerta)` (mesma assinatura; `NotificadorTelegram` continua chamando igual).

- [ ] **Step 1: Reescrever os testes de `formatar` para o novo formato**

Em `MensagemAlertaTest` (`DETECTADO` = `2026-12-07T17:32:00Z`, 14:32 em Brasília):

```java
@Test
void formataQuedaEmLinhas() {
    var alerta = new MovimentoRelevante(1L, "BTCUSDT", Movimento.CAIU,
            new BigDecimal("91500"), new BigDecimal("88645.2"), new BigDecimal("-3.1200"), 60, DETECTADO);
    assertThat(MensagemAlerta.formatar(alerta)).isEqualTo(
            "<b>Alerta de queda</b> · #BTC\n"
            + "🔴 −3,1% em 60 min\n"
            + "Preço: US$ 88.645,20\n"
            + "Máx. da janela: US$ 91.500,00\n"
            + "<i>07/12 14:32 (Brasília)</i>");
}

@Test
void formataAltaEmLinhasArredondandoParaCima() {
    var alerta = new MovimentoRelevante(2L, "XRPUSDT", Movimento.SUBIU,
            new BigDecimal("2.1834"), new BigDecimal("2.25"), new BigDecimal("3.0503"), 60, DETECTADO);
    assertThat(MensagemAlerta.formatar(alerta)).isEqualTo(
            "<b>Alerta de alta</b> · #XRP\n"
            + "🟢 +3,1% em 60 min\n"
            + "Preço: US$ 2,25\n"
            + "Mín. da janela: US$ 2,1834\n"
            + "<i>07/12 14:32 (Brasília)</i>");
}

@Test
void meioArredondaParaCima()        // variação 2.45 SUBIU → contém "🟢 +2,5% em 60 min"
@Test
void simboloSemUsdtFicaInteiro()    // "BTCBRL" → começa com "<b>Alerta de alta</b> · #BTCBRL\n"
@Test
void simboloSoUsdtNaoFicaVazio()    // "USDT" → começa com "<b>Alerta de alta</b> · #USDT\n"
```

Ajustar `escapaSimboloComCaracteresDeHtml` para esperar `contains("#A&lt;B&amp;C")`. Manter `precoBaratoGanhaMaisCasas` sem mudança.

- [ ] **Step 2: Rodar e ver falhar**

Run: `./mvnw -q test -Dtest=MensagemAlertaTest`
Expected: FAIL nos testes de formato (texto antigo `📉 <b>BTCUSDT</b> caiu ...`); `precoBaratoGanhaMaisCasas` passa.

- [ ] **Step 3: Reescrever `formatar` em `MensagemAlerta.java`**

Montar as 5 linhas da Global Constraints. Helpers privados: `hashtag(String simbolo)` (tira o sufixo `USDT` se sobrar algo) e `variacao(BigDecimal)` (abs, padrão `#,##0.0`, reaproveitando o `formato(...)` existente, que já usa HALF_UP). Atualizar o exemplo `<pre>` do javadoc da classe para o novo formato.

- [ ] **Step 4: Rodar a suíte inteira**

Run: `./mvnw -q verify`
Expected: exit 0 (testes e checkstyle). `NotificadorTelegramTest` e `MensagemResumoTest` continuam verdes, porque não dependem do texto antigo do alerta. Se algum depender, ajustar só a expectativa de texto.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/bc_monitor/service/MensagemAlerta.java src/test/java/com/example/bc_monitor/service/MensagemAlertaTest.java README.md
git -c user.name=cauacouto -c user.email=157544728+cauacouto@users.noreply.github.com commit -m "feat: alerta do Telegram organizado em linhas"
```
