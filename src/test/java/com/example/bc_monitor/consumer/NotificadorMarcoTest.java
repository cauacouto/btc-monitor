package com.example.bc_monitor.consumer;

import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.config.AlertaProperties;
import com.example.bc_monitor.config.TelegramProperties;
import com.example.bc_monitor.dto.MarcoAtingido;
import com.example.bc_monitor.entity.Marco;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.MarcoRepository;
import com.example.bc_monitor.service.MensagemMarco;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificadorMarcoTest {

    private static final Instant AGORA = Instant.parse("2026-12-14T15:00:00Z");

    private final TelegramClient telegram = mock(TelegramClient.class);
    private final MarcoRepository repositorio = mock(MarcoRepository.class);
    private final AlertaRepository alertas = mock(AlertaRepository.class);
    // janela 60 min, limiar 2%, cooldown 60 min, reforço 2x, atraso máximo 120 s
    private final AlertaProperties alertaProps = new AlertaProperties(60, 240, new BigDecimal("2"), 120,
            Map.of(), new AlertaProperties.Manada("BTCUSDT", 60, new BigDecimal("1.5")));
    private final NotificadorMarco notificador = new NotificadorMarco(telegram, repositorio, alertas, alertaProps,
            Clock.fixed(AGORA, ZoneOffset.UTC), new TelegramProperties(true, "t", "c", "https://x", 30, "dev", "Cryptooiabot"));

    private Marco marco;

    @BeforeEach
    void preparar() {
        when(telegram.ativo()).thenReturn(true);
        marco = new Marco("BTCUSDT", new BigDecimal("48000"), Movimento.SUBIU, new BigDecimal("48010"), AGORA.minusSeconds(5));
        when(repositorio.findById(7L)).thenReturn(Optional.of(marco));
    }

    private static MarcoAtingido evento(Long id, Instant detectadoEm) {
        return new MarcoAtingido(id, "BTCUSDT", new BigDecimal("48000"), Movimento.SUBIU, new BigDecimal("48010"), detectadoEm);
    }

    @Test
    void enviaEMarcaNotificado() {
        MarcoAtingido e = evento(7L, AGORA.minusSeconds(5));

        notificador.notificar(e);

        verify(telegram).enviar(MensagemMarco.formatar(e));
        verify(repositorio).save(marco);
        assertThat(marco.getNotificadoEm()).isEqualTo(AGORA);
    }

    @Test
    void alertaDe2GravadoDepoisDaDeteccaoCalaOMarco() {
        // a mesma leitura disparou o alerta de 2% e o marco; o detector de marco consultou antes de o
        // alerta ser gravado, mas quando o evento chega aqui o alerta já está no banco
        Instant detectadoEm = AGORA.minusSeconds(5);
        when(alertas.existsBySimboloAndDirecaoAndDetectadoEmAfter("BTCUSDT", Movimento.SUBIU,
                detectadoEm.minus(Duration.ofMinutes(60)))).thenReturn(true);

        notificador.notificar(evento(7L, detectadoEm));

        verify(telegram, never()).enviar(anyString());
    }

    @Test
    void naoReenviaMarcoJaNotificado() {
        marco.marcarNotificado(AGORA.minusSeconds(2));

        notificador.notificar(evento(7L, AGORA.minusSeconds(5)));

        verify(telegram, never()).enviar(anyString());
        verify(repositorio, never()).save(any());
    }

    @Test
    void descartaEventoVelho() {
        notificador.notificar(evento(7L, AGORA.minus(Duration.ofMinutes(31))));

        verify(telegram, never()).enviar(anyString());
        verify(repositorio, never()).save(any());
    }

    @Test
    void telegramDesligadoNaoEnvia() {
        when(telegram.ativo()).thenReturn(false);

        notificador.notificar(evento(7L, AGORA.minusSeconds(5)));

        verify(telegram, never()).enviar(anyString());
    }

    @Test
    void marcoForaDoBancoNaoEnvia() {
        notificador.notificar(evento(99L, AGORA.minusSeconds(5)));

        verify(telegram, never()).enviar(anyString());
    }
}
