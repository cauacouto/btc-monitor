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
     * O que vira alerta. {@code acumulado} = o movimento somado desde a referência de um alerta
     * anterior ainda dentro do cooldown ("segue caindo: 4% no acumulado").
     */
    public record Decisao(Movimento direcao, BigDecimal precoReferencia, BigDecimal variacaoPercentual,
                          boolean acumulado) {

        static Decisao nova(Avaliacao avaliacao) {
            return new Decisao(avaliacao.direcao(), avaliacao.precoReferencia(), avaliacao.variacaoPercentual(), false);
        }
    }

    /**
     * Decide se a avaliação vira alerta, olhando o último alerta da moeda <b>na mesma direção</b>
     * (quem chama busca por moeda + direção, então SUBIU e CAIU têm cooldowns independentes):
     * <ul>
     *   <li>nenhum alerta anterior, ou cooldown vencido → alerta novo</li>
     *   <li>dentro do cooldown, o acumulado desde a referência do último alerta ≥ |último| × multiplicador
     *       → alerta acumulado, com a mesma referência</li>
     *   <li>senão, dentro do cooldown, |variação da janela| ≥ |último| × multiplicador → alerta novo
     *       (subiu acima do topo antigo e desabou bem mais que da outra vez)</li>
     *   <li>senão, nada: uma nova perna do mesmo tamanho dentro do cooldown não repete o aviso</li>
     * </ul>
     * Como o acumulado guarda a referência original, a cadeia fica 2% → 4% → 8% contra o mesmo topo ou fundo.
     *
     * @param atual preço da leitura que está sendo avaliada
     */
    public static Optional<Decisao> decidir(Optional<Alerta> ultimo, Avaliacao nova, BigDecimal atual, Instant agora,
                                            Duration cooldown, BigDecimal multiplicadorReforco) {
        if (ultimo.isEmpty()) {
            return Optional.of(Decisao.nova(nova));
        }
        Alerta anterior = ultimo.get();
        if (!agora.isBefore(anterior.getDetectadoEm().plus(cooldown))) {
            return Optional.of(Decisao.nova(nova));
        }
        if (anterior.getDirecao() != nova.direcao()) {
            throw new IllegalArgumentException("o último alerta precisa ser da mesma direção da avaliação");
        }
        BigDecimal reforco = anterior.getVariacaoPercentual().abs().multiply(multiplicadorReforco);
        // o acumulado primeiro: mantém a cadeia contra o topo/fundo original
        BigDecimal acumulado = variacaoPercentual(anterior.getPrecoReferencia(), atual);
        boolean mesmoSentido = nova.direcao() == Movimento.SUBIU ? acumulado.signum() > 0 : acumulado.signum() < 0;
        if (mesmoSentido && acumulado.abs().compareTo(reforco) >= 0) {
            return Optional.of(new Decisao(nova.direcao(), anterior.getPrecoReferencia(), acumulado, true));
        }
        if (nova.variacaoPercentual().abs().compareTo(reforco) >= 0) {
            return Optional.of(Decisao.nova(nova));
        }
        return Optional.empty();
    }

    /**
     * Filtro do efeito manada: se o líder (BTC) já alertou na mesma direção há pouco, a altcoin só
     * vira alerta novo se andar {@code multiplicador} vezes o próprio limiar, isto é, se se descolou do mercado.
     */
    public static boolean passaManada(BigDecimal variacaoPercentual, BigDecimal limiar, boolean liderAlertou,
                                      BigDecimal multiplicador) {
        return !liderAlertou || variacaoPercentual.abs().compareTo(limiar.multiply(multiplicador)) >= 0;
    }
}
