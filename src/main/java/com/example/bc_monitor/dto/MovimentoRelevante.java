package com.example.bc_monitor.dto;

import com.example.bc_monitor.enums.Movimento;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Evento publicado em btc.alertas. {@code alertaId} aponta para a linha em {@code alerta},
 * para o notificador marcar quando a mensagem saiu.
 */
public record MovimentoRelevante(
        Long alertaId,
        String simbolo,
        Movimento direcao,
        BigDecimal precoReferencia,
        BigDecimal precoAtual,
        BigDecimal variacaoPercentual,
        int janelaMinutos,
        Instant detectadoEm
) { }
