package com.example.bc_monitor.service;

import com.example.bc_monitor.config.MarcoProperties;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RegraMarcoTest {

    private static final BigDecimal MIL = new BigDecimal("1000");

    private static Optional<BigDecimal> cruzado(String anterior, String atual, BigDecimal degrau) {
        return RegraMarco.cruzado(new BigDecimal(anterior), new BigDecimal(atual), degrau);
    }

    @Test
    void subidaCruzaUmMarco() {
        assertThat(cruzado("47990", "48010", MIL)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("48000"));
    }

    @Test
    void quedaCruzaUmMarco() {
        assertThat(cruzado("48010", "47990", MIL)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("48000"));
    }

    @Test
    void varioMarcosPegaOMaisDistante() {
        assertThat(cruzado("47900", "50100", MIL)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("50000"));
        assertThat(cruzado("50100", "47900", MIL)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("48000"));
    }

    @Test
    void semCruzamento() {
        assertThat(cruzado("48100", "48900", MIL)).isEmpty();
        assertThat(cruzado("48100", "48100", MIL)).isEmpty();
    }

    @Test
    void precoExatamenteNoMarco() {
        assertThat(cruzado("47990", "48000", MIL)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("48000"));
        assertThat(cruzado("48000", "48010", MIL)).isEmpty();
        assertThat(cruzado("48010", "48000", MIL)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("48000"));
    }

    @Test
    void degrauDecimal() {
        assertThat(cruzado("0.7999", "0.8001", new BigDecimal("0.05")))
                .hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("0.80"));
    }

    @Test
    void propriedadesRejeitamDegrauInvalido() {
        assertThatThrownBy(() -> new MarcoProperties(Map.of("BTCUSDT", BigDecimal.ZERO), 24))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarcoProperties(Map.of("BTCUSDT", new BigDecimal("-5")), 24))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarcoProperties(Map.of("BTCUSDT", MIL), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
