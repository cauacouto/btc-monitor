package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.MovimentoRelevante;
import com.example.bc_monitor.enums.Movimento;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class MensagemAlertaTest {

    // 17:32 UTC = 14:32 em Brasília
    private static final Instant DETECTADO = Instant.parse("2026-12-07T17:32:00Z");

    private static MovimentoRelevante alerta(String simbolo, Movimento direcao, String referencia, String atual,
                                             String variacao) {
        return new MovimentoRelevante(1L, simbolo, direcao, new BigDecimal(referencia), new BigDecimal(atual),
                new BigDecimal(variacao), 60, DETECTADO);
    }

    @Test
    void formataQuedaEmLinhas() {
        assertThat(MensagemAlerta.formatar(alerta("BTCUSDT", Movimento.CAIU, "91500", "88645.2", "-3.1200")))
                .isEqualTo("<b>Alerta de queda</b> · #BTC\n"
                        + "🔴 −3,1% em 60 min\n"
                        + "Preço: US$ 88.645,20\n"
                        + "Máx. da janela: US$ 91.500,00\n"
                        + "<i>07/12 14:32 (Brasília)</i>");
    }

    @Test
    void formataAltaEmLinhasArredondandoParaCima() {
        assertThat(MensagemAlerta.formatar(alerta("XRPUSDT", Movimento.SUBIU, "2.1834", "2.25", "3.0503")))
                .isEqualTo("<b>Alerta de alta</b> · #XRP\n"
                        + "🟢 +3,1% em 60 min\n"
                        + "Preço: US$ 2,25\n"
                        + "Mín. da janela: US$ 2,1834\n"
                        + "<i>07/12 14:32 (Brasília)</i>");
    }

    @Test
    void meioArredondaParaCima() {
        assertThat(MensagemAlerta.formatar(alerta("BTCUSDT", Movimento.SUBIU, "100", "102.45", "2.45")))
                .contains("🟢 +2,5% em 60 min\n");
    }

    @Test
    void simboloSemUsdtFicaInteiro() {
        assertThat(MensagemAlerta.formatar(alerta("BTCBRL", Movimento.SUBIU, "100", "103", "3")))
                .startsWith("<b>Alerta de alta</b> · #BTCBRL\n");
    }

    @Test
    void simboloSoUsdtNaoFicaVazio() {
        assertThat(MensagemAlerta.formatar(alerta("USDT", Movimento.SUBIU, "1", "1.03", "3")))
                .startsWith("<b>Alerta de alta</b> · #USDT\n");
    }

    @Test
    void precoBaratoGanhaMaisCasas() {
        assertThat(MensagemAlerta.preco(new BigDecimal("0.00001234"))).isEqualTo("US$ 0,00001234");
        assertThat(MensagemAlerta.preco(new BigDecimal("144.6789"))).isEqualTo("US$ 144,68");
    }

    @Test
    void escapaSimboloComCaracteresDeHtml() {
        MovimentoRelevante alerta = new MovimentoRelevante(3L, "A<B&C", Movimento.SUBIU,
                BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("900"), 60, DETECTADO);

        assertThat(MensagemAlerta.formatar(alerta)).contains("#A&lt;B&amp;C");
    }
}
