package com.example.bc_monitor.dto;

import java.math.BigDecimal;
import java.time.Instant;


public record PrecoColetado(

        String simbolo,
        BigDecimal preco,
        BigDecimal variacao24h,
        Instant coletadoEm,
        // volume negociado nas últimas 24 h, em USDT; pode vir nulo em mensagens antigas do tópico
        BigDecimal volume24h
) { }
