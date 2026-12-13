package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.MarcoAtingido;
import com.example.bc_monitor.enums.Movimento;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class MensagemMarcoTest {

    private static final Instant QUANDO = Instant.parse("2026-12-14T18:32:00Z");

    @Test
    void subida() {
        String texto = MensagemMarco.formatar(new MarcoAtingido(1L, "BTCUSDT", new BigDecimal("48000.00000000"),
                Movimento.SUBIU, new BigDecimal("48012.40"), QUANDO));

        assertThat(texto)
                .contains("🎯 <b>BTC</b> passou de US$ 48.000 ▲")
                .contains("Agora: US$ 48.012,40")
                .contains("14/12 15:32 (Brasília)");
    }

    @Test
    void queda() {
        String texto = MensagemMarco.formatar(new MarcoAtingido(2L, "ETHUSDT", new BigDecimal("1450"),
                Movimento.CAIU, new BigDecimal("1449.10"), QUANDO));

        assertThat(texto).contains("🎯 <b>ETH</b> voltou abaixo de US$ 1.450 ▼");
    }

    @Test
    void valorDoMarcoSemCasasOuComDuas() {
        assertThat(MensagemMarco.valor(new BigDecimal("48000.00000000"))).isEqualTo("US$ 48.000");
        assertThat(MensagemMarco.valor(new BigDecimal("0.80000000"))).isEqualTo("US$ 0,80");
        assertThat(MensagemMarco.valor(new BigDecimal("57.5"))).isEqualTo("US$ 57,50");
    }
}
