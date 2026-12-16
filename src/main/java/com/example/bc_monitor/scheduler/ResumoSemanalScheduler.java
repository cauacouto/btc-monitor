package com.example.bc_monitor.scheduler;

import com.example.bc_monitor.service.Metricas;
import com.example.bc_monitor.service.ResumoSemanalService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Dispara o resumo da semana no domingo às 13:00 UTC (10h de Brasília), com rodadas extras às 13:15 e
 * 13:30: o serviço é idempotente, então elas só agem se a primeira falhou. Sem geração na subida da app.
 */
@Component
@Slf4j
public class ResumoSemanalScheduler {

    private final ResumoSemanalService service;
    private final Metricas metricas;

    public ResumoSemanalScheduler(ResumoSemanalService service, Metricas metricas) {
        this.service = service;
        this.metricas = metricas;
    }

    @Scheduled(cron = "${semanal.cron}", zone = "UTC")
    public void noHorario() {
        try {
            service.publicar(service.hoje());
        } catch (RuntimeException e) {
            log.error("resumo da semana falhou, tento na próxima rodada: {}", e.getMessage());
            metricas.semanal(Metricas.FALHA);
        }
    }
}
