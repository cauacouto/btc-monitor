package com.example.bc_monitor.scheduler;

import com.example.bc_monitor.service.AberturaService;
import com.example.bc_monitor.service.Metricas;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AberturaSchedulerTest {

    private static final LocalDate DIA = LocalDate.of(2026, 12, 14);

    private final AberturaService service = mock(AberturaService.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AberturaScheduler scheduler = new AberturaScheduler(service, new Metricas(registry));

    @Test
    void publicaODiaDeHoje() {
        when(service.hoje()).thenReturn(DIA);

        scheduler.noHorario();

        verify(service).publicar(DIA);
    }

    @Test
    void falhaViraMetricaENaoPropaga() {
        when(service.hoje()).thenReturn(DIA);
        when(service.publicar(DIA)).thenThrow(new IllegalStateException("Telegram fora"));

        assertThatCode(scheduler::noHorario).doesNotThrowAnyException();

        assertThat(registry.find("btc.aberturas").tag("resultado", Metricas.FALHA).counter().count()).isEqualTo(1);
    }
}
