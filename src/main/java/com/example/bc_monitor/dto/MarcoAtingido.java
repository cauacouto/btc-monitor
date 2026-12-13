package com.example.bc_monitor.dto;

import com.example.bc_monitor.enums.Movimento;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Evento publicado em btc.marcos. {@code marcoId} aponta para a linha em {@code marco},
 * para o notificador marcar quando a mensagem saiu.
 */
public record MarcoAtingido(
        Long marcoId,
        String simbolo,
        BigDecimal valor,
        Movimento direcao,
        BigDecimal precoAtual,
        Instant detectadoEm
) { }
