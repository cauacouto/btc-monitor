package com.example.bc_monitor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * Regras do alerta de movimentação relevante ({@code btc.alerta.*}).
 *
 * @param janelaMinutos        tamanho da janela deslizante comparada com o preço atual
 * @param limiarPercentual     variação mínima, em %, contra a mínima/máxima da janela
 * @param cooldownMinutos      tempo sem novo alerta da mesma moeda na mesma direção
 * @param multiplicadorReforco dentro do cooldown, só alerta de novo se a variação for N vezes a do último alerta
 * @param atrasoMaximoSegundos leitura mais velha que isso só alimenta a janela, nunca vira alerta
 */
@ConfigurationProperties("btc.alerta")
public record AlertaProperties(
        int janelaMinutos,
        BigDecimal limiarPercentual,
        int cooldownMinutos,
        BigDecimal multiplicadorReforco,
        int atrasoMaximoSegundos
) {

    public AlertaProperties {
        if (janelaMinutos <= 0 || cooldownMinutos < 0 || atrasoMaximoSegundos <= 0) {
            throw new IllegalArgumentException("btc.alerta: janela, cooldown e atraso precisam ser positivos");
        }
        if (limiarPercentual == null || limiarPercentual.signum() <= 0) {
            throw new IllegalArgumentException("btc.alerta.limiar-percentual precisa ser maior que zero");
        }
        if (multiplicadorReforco == null || multiplicadorReforco.compareTo(BigDecimal.ONE) <= 0) {
            throw new IllegalArgumentException("btc.alerta.multiplicador-reforco precisa ser maior que 1");
        }
    }

    public Duration janela() {
        return Duration.ofMinutes(janelaMinutos);
    }

    public Duration cooldown() {
        return Duration.ofMinutes(cooldownMinutos);
    }

    public Duration atrasoMaximo() {
        return Duration.ofSeconds(atrasoMaximoSegundos);
    }
}
