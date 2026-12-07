package com.example.bc_monitor.scheduler;

import com.example.bc_monitor.service.ColetaService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class Scheduler {

    private final ColetaService coletaService;

    public Scheduler(ColetaService coletaService) {
        this.coletaService = coletaService;
    }

    @Scheduled(fixedDelayString = "${btc.coleta.intervalo}")
    public void executar(){

        coletaService.coletar();
    }
}
