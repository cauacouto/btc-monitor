package com.example.bc_monitor.service;

import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.Optional;

/**
 * Regra pura do alerta: sem Kafka, sem banco, sem relógio. Tudo entra por parâmetro,
 * então dá para testar cada limite com números exatos.
 */
public final class RegraMovimento {

    private static final BigDecimal CEM = BigDecimal.valueOf(100);

    private RegraMovimento() {
    }

    /**
     * @param precoReferencia mínima da janela (SUBIU) ou máxima da janela (CAIU)
     */
    public record Avaliacao(Movimento direcao, BigDecimal precoReferencia, BigDecimal variacaoPercentual) { }

    /** Mesma conta do AnalisadorVariacao: (atual − referência) × 100 ÷ referência, 4 casas, HALF_UP. */
    public static BigDecimal variacaoPercentual(BigDecimal referencia, BigDecimal atual) {
        return atual.subtract(referencia)
                .multiply(CEM)
                .divide(referencia, 4, RoundingMode.HALF_UP);
    }

    /**
     * Compara o preço atual com a mínima e a máxima da janela.
     * Subida = atual contra a mínima; queda = atual contra a máxima.
     * Se as duas passarem do limiar (janela muito larga), vence a maior em módulo.
     */
    public static Optional<Avaliacao> avaliar(Collection<BigDecimal> janela, BigDecimal atual, BigDecimal limiar) {
        if (janela.isEmpty()) {
            return Optional.empty();
        }
        BigDecimal minimo = Collections.min(janela);
        BigDecimal maximo = Collections.max(janela);
        BigDecimal subida = variacaoPercentual(minimo, atual);
        BigDecimal queda = variacaoPercentual(maximo, atual);

        boolean subiu = subida.compareTo(limiar) >= 0;
        boolean caiu = queda.compareTo(limiar.negate()) <= 0;

        if (subiu && (!caiu || subida.abs().compareTo(queda.abs()) >= 0)) {
            return Optional.of(new Avaliacao(Movimento.SUBIU, minimo, subida));
        }
        if (caiu) {
            return Optional.of(new Avaliacao(Movimento.CAIU, maximo, queda));
        }
        return Optional.empty();
    }

    /**
     * Decide se a avaliação vira alerta, olhando o último alerta da moeda <b>na mesma direção</b>
     * (quem chama busca por moeda + direção, então SUBIU e CAIU têm cooldowns independentes):
     * <ul>
     *   <li>nenhum alerta anterior, ou cooldown vencido → alerta</li>
     *   <li>dentro do cooldown → só se |variação| ≥ |último| × multiplicador</li>
     * </ul>
     * O reforço é relativo ao último alerta (2,5% → 5% → 10%), então uma queda que continua
     * gera poucos avisos em vez de um a cada leitura.
     */
    public static boolean deveAlertar(Optional<Alerta> ultimo, Avaliacao nova, Instant agora,
                                      Duration cooldown, BigDecimal multiplicadorReforco) {
        if (ultimo.isEmpty()) {
            return true;
        }
        Alerta anterior = ultimo.get();
        if (!agora.isBefore(anterior.getDetectadoEm().plus(cooldown))) {
            return true;
        }
        if (anterior.getDirecao() != nova.direcao()) {
            throw new IllegalArgumentException("o último alerta precisa ser da mesma direção da avaliação");
        }
        BigDecimal reforco = anterior.getVariacaoPercentual().abs().multiply(multiplicadorReforco);
        return nova.variacaoPercentual().abs().compareTo(reforco) >= 0;
    }
}
