package com.example.bc_monitor.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Um candle da Binance. A API devolve cada candle como array posicional:
 * [abertoEm, abertura, máxima, mínima, fechamento, volume, fechadoEm, volumeQuote, ...].
 */
public record BinanceKline(
        Instant abertoEm,
        BigDecimal abertura,
        BigDecimal maxima,
        BigDecimal minima,
        BigDecimal fechamento,
        Instant fechadoEm,
        BigDecimal volumeQuote
) {

    public static BinanceKline deLinha(List<Object> linha) {
        return new BinanceKline(
                instante(linha.get(0)),
                decimal(linha.get(1)),
                decimal(linha.get(2)),
                decimal(linha.get(3)),
                decimal(linha.get(4)),
                instante(linha.get(6)),
                decimal(linha.get(7))
        );
    }

    private static Instant instante(Object valor) {
        return Instant.ofEpochMilli(((Number) valor).longValue());
    }

    private static BigDecimal decimal(Object valor) {
        // preços chegam como texto ("64366.66000000"): BigDecimal direto do texto, sem passar por double
        return new BigDecimal(String.valueOf(valor));
    }
}
