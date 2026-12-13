package com.example.bc_monitor.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * Regra pura do marco de preço: sem Kafka, sem banco, sem relógio.
 * Marco = múltiplo do degrau. Subida cruza os múltiplos em (anterior, atual]; queda, em [atual, anterior).
 */
public final class RegraMarco {

    private RegraMarco() {
    }

    /** @return o marco cruzado mais distante do preço anterior, ou vazio se nenhum foi cruzado */
    public static Optional<BigDecimal> cruzado(BigDecimal anterior, BigDecimal atual, BigDecimal degrau) {
        int comparacao = atual.compareTo(anterior);
        if (comparacao > 0) {
            BigDecimal marco = atual.divide(degrau, 0, RoundingMode.FLOOR).multiply(degrau);
            return marco.compareTo(anterior) > 0 ? Optional.of(marco) : Optional.empty();
        }
        if (comparacao < 0) {
            BigDecimal marco = atual.divide(degrau, 0, RoundingMode.CEILING).multiply(degrau);
            return marco.compareTo(anterior) < 0 ? Optional.of(marco) : Optional.empty();
        }
        return Optional.empty();
    }
}
