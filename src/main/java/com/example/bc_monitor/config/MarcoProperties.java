package com.example.bc_monitor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

/**
 * Marcos de preço ({@code btc.marco.*}).
 *
 * @param degraus        por símbolo, o intervalo entre marcos (BTCUSDT=1000 → 47.000, 48.000, ...);
 *                       moeda sem degrau não tem marco
 * @param repeticaoHoras o mesmo marco não é anunciado de novo antes disso, em nenhuma direção
 */
@ConfigurationProperties("btc.marco")
public record MarcoProperties(Map<String, BigDecimal> degraus, int repeticaoHoras) {

    public MarcoProperties {
        degraus = degraus == null ? Map.of() : Map.copyOf(degraus);
        degraus.forEach((simbolo, degrau) -> {
            if (degrau == null || degrau.signum() <= 0) {
                throw new IllegalArgumentException("btc.marco.degraus." + simbolo + " precisa ser maior que zero");
            }
        });
        if (repeticaoHoras <= 0) {
            throw new IllegalArgumentException("btc.marco.repeticao-horas precisa ser maior que zero");
        }
    }

    public Duration repeticao() {
        return Duration.ofHours(repeticaoHoras);
    }
}
