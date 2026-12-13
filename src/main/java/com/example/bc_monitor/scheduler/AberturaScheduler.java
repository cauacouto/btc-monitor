package com.example.bc_monitor.scheduler;

import com.example.bc_monitor.service.AberturaService;
import com.example.bc_monitor.service.Metricas;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Dispara a abertura do dia às 12:00 UTC (9h de Brasília), com rodadas extras às 12:15 e 12:30:
 * o serviço é idempotente, então elas só agem se a primeira falhou. Sem geração na subida da app:
 * abertura das 9h fora de hora não faz sentido.
 */
@Component
@Slf4j
public class AberturaScheduler {

    private final AberturaService service;
    private final Metricas metricas;

    public AberturaScheduler(AberturaService service, Metricas metricas) {
        this.service = service;
        this.metricas = metricas;
    }

    @Scheduled(cron = "${abertura.cron}", zone = "UTC")
    public void noHorario() {
        try {
            service.publicar(service.hoje());
        } catch (RuntimeException e) {
            log.error("abertura do dia falhou, tento na próxima rodada: {}", e.getMessage());
            metricas.abertura(Metricas.FALHA);
        }
    }
}
