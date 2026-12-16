package com.example.bc_monitor.scheduler;

import com.example.bc_monitor.service.Metricas;
import com.example.bc_monitor.service.ResumoSemanalService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ResumoSemanalSchedulerTest {

    private static final LocalDate DIA = LocalDate.of(2026, 12, 20);

    private final ResumoSemanalService service = mock(ResumoSemanalService.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ResumoSemanalScheduler scheduler = new ResumoSemanalScheduler(service, new Metricas(registry));

    @Test
    void publicaOResumoDeHoje() {
        when(service.hoje()).thenReturn(DIA);

        scheduler.noHorario();

        verify(service).publicar(DIA);
    }

    @Test
    void cronDoArquivoDisparaNoDomingoAs13hUtc() throws java.io.IOException {
        java.util.Properties props = new java.util.Properties();
        try (var arquivo = getClass().getResourceAsStream("/application.properties")) {
            props.load(new java.io.InputStreamReader(arquivo, java.nio.charset.StandardCharsets.UTF_8));
        }
        var cron = org.springframework.scheduling.support.CronExpression.parse(props.getProperty("semanal.cron"));

        // sábado 19/12 23:00 UTC → domingo 20/12 13:00, 13:15 e 13:30 UTC → domingo seguinte
        var sabado = java.time.ZonedDateTime.parse("2026-12-19T23:00:00Z");
        var primeira = cron.next(sabado);
        var segunda = cron.next(primeira);
        var terceira = cron.next(segunda);
        assertThat(primeira).isEqualTo(java.time.ZonedDateTime.parse("2026-12-20T13:00:00Z"));
        assertThat(segunda).isEqualTo(java.time.ZonedDateTime.parse("2026-12-20T13:15:00Z"));
        assertThat(terceira).isEqualTo(java.time.ZonedDateTime.parse("2026-12-20T13:30:00Z"));
        assertThat(cron.next(terceira)).isEqualTo(java.time.ZonedDateTime.parse("2026-12-27T13:00:00Z"));
    }

    @Test
    void falhaViraMetricaENaoPropaga() {
        when(service.hoje()).thenReturn(DIA);
        when(service.publicar(DIA)).thenThrow(new IllegalStateException("Telegram fora"));

        assertThatCode(scheduler::noHorario).doesNotThrowAnyException();

        assertThat(registry.find("btc.semanais").tag("resultado", Metricas.FALHA).counter().count()).isEqualTo(1);
    }
}
