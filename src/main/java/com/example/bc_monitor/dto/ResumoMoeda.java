package com.example.bc_monitor.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * O dia de uma moeda, calculado pelo backend a partir do candle diário fechado da Binance.
 *
 * @param fechamentosHorarios fechamento de cada hora do dia (até 24), para o mini gráfico
 */
public record ResumoMoeda(
        String simbolo,
        BigDecimal abertura,
        BigDecimal maxima,
        BigDecimal minima,
        BigDecimal fechamento,
        BigDecimal volumeQuote,
        List<BigDecimal> fechamentosHorarios
) {

    private static final BigDecimal CEM = BigDecimal.valueOf(100);

    public ResumoMoeda {
        fechamentosHorarios = fechamentosHorarios == null ? List.of() : List.copyOf(fechamentosHorarios);
    }

    public static ResumoMoeda de(String simbolo, BinanceKline diario, List<BinanceKline> horarios) {
        return new ResumoMoeda(simbolo, diario.abertura(), diario.maxima(), diario.minima(), diario.fechamento(),
                diario.volumeQuote(), horarios.stream().map(BinanceKline::fechamento).toList());
    }

    /** Variação de abertura a fechamento, em %. */
    public BigDecimal variacaoPercentual() {
        return fechamento.subtract(abertura).multiply(CEM).divide(abertura, 2, RoundingMode.HALF_UP);
    }

    /** Amplitude do dia (máxima contra mínima), em %: quanto a moeda "andou". */
    public BigDecimal amplitudePercentual() {
        return maxima.subtract(minima).multiply(CEM).divide(minima, 2, RoundingMode.HALF_UP);
    }

    /** Símbolo sem a moeda de cotação: BTCUSDT → BTC. */
    public String ticker() {
        return simbolo.endsWith("USDT") ? simbolo.substring(0, simbolo.length() - 4) : simbolo;
    }
}
