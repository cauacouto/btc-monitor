package com.example.bc_monitor.scheduler;

import com.example.bc_monitor.service.Metricas;
import com.example.bc_monitor.service.ResumoDiarioService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Dispara o resumo do dia que acabou de fechar (00:00 UTC = 21h de Brasília).
 * Roda às 00:05, 01:05, 02:05 e 03:05 UTC: o serviço é idempotente, então as rodadas extras só
 * agem se a primeira falhou (Binance, Telegram). Na subida da app, gera o de ontem se faltar.
 */
@Component
@Slf4j
public class ResumoDiarioScheduler {

    private final ResumoDiarioService service;
    private final boolean gerarNaSubida;
    private final Metricas metricas;

    public ResumoDiarioScheduler(ResumoDiarioService service,
                                 @Value("${resumo.gerar-na-subida:true}") boolean gerarNaSubida,
                                 Metricas metricas) {
        this.service = service;
        this.gerarNaSubida = gerarNaSubida;
        this.metricas = metricas;
    }

    @Scheduled(cron = "${resumo.cron}", zone = "UTC")
    public void noFechamento() {
        executar("agendado");
    }

    @EventListener(ApplicationReadyEvent.class)
    public void naSubida() {
        if (gerarNaSubida) {
            executar("na subida");
        }
    }

    private void executar(String origem) {
        try {
            service.gerar(service.ontem());
        } catch (RuntimeException e) {
            log.error("resumo diário ({}) falhou, tento na próxima rodada: {}", origem, e.getMessage());
            metricas.resumo(Metricas.FALHA);
        }
    }
}
