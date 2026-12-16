package com.example.bc_monitor.dto;

import com.example.bc_monitor.enums.Movimento;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Evento publicado em btc.alertas. {@code alertaId} aponta para a linha em {@code alerta},
 * para o notificador marcar quando a mensagem saiu. {@code acumulado}: variação somada desde a
 * referência de um alerta anterior (evento antigo, sem o campo, chega como false).
 */
public record MovimentoRelevante(
        Long alertaId,
        String simbolo,
        Movimento direcao,
        BigDecimal precoReferencia,
        BigDecimal precoAtual,
        BigDecimal variacaoPercentual,
        int janelaMinutos,
        Instant detectadoEm,
        Boolean acumulado
) {

    /** Boolean e não boolean: o Jackson 3 recusa primitivo ausente, e o evento antigo não tem o campo. */
    public MovimentoRelevante {
        acumulado = Boolean.TRUE.equals(acumulado);
    }
}
