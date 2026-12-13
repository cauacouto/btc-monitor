package com.example.bc_monitor.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Uma moeda na abertura do dia: preço às 21h de Brasília (abertura do candle diário da Binance)
 * e o preço agora.
 */
public record AberturaMoeda(String simbolo, BigDecimal abertura, BigDecimal atual) {

    private static final BigDecimal CEM = BigDecimal.valueOf(100);

    /** (atual − abertura) × 100 ÷ abertura, 4 casas, HALF_UP. */
    public BigDecimal variacaoPercentual() {
        return atual.subtract(abertura).multiply(CEM).divide(abertura, 4, RoundingMode.HALF_UP);
    }
}
