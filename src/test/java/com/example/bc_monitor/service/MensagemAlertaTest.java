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

    @Test
    void formataQuedaContraMaximaDaJanela() {
        MovimentoRelevante alerta = new MovimentoRelevante(1L, "BTCUSDT", Movimento.CAIU,
                new BigDecimal("91500"), new BigDecimal("88645.2"), new BigDecimal("-3.1200"), 60, DETECTADO);

        assertThat(MensagemAlerta.formatar(alerta)).isEqualTo(
                "📉 <b>BTCUSDT</b> caiu 3,12% em 60 min\n"
                        + "Máx. da janela: US$ 91.500,00 → agora: US$ 88.645,20\n"
                        + "<i>07/12 14:32 (Brasília)</i>");
    }

    @Test
    void formataAltaContraMinimaDaJanela() {
        MovimentoRelevante alerta = new MovimentoRelevante(2L, "XRPUSDT", Movimento.SUBIU,
                new BigDecimal("2.1834"), new BigDecimal("2.25"), new BigDecimal("3.0503"), 60, DETECTADO);

        assertThat(MensagemAlerta.formatar(alerta))
                .startsWith("📈 <b>XRPUSDT</b> subiu 3,05% em 60 min\n")
                .contains("Mín. da janela: US$ 2,1834 → agora: US$ 2,25\n");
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

        assertThat(MensagemAlerta.formatar(alerta)).contains("<b>A&lt;B&amp;C</b>");
    }
}
