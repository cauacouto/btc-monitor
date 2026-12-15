package com.example.bc_monitor.consumer;

import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.client.TelegramClient.TelegramIndisponivelException;
import com.example.bc_monitor.config.TelegramProperties;
import com.example.bc_monitor.dto.MovimentoRelevante;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.repository.AlertaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificadorTelegramTest {

    private static final Instant AGORA = Instant.parse("2026-12-07T15:00:00Z");

    private final TelegramClient telegram = mock(TelegramClient.class);
    private final AlertaRepository repositorio = mock(AlertaRepository.class);
    private final NotificadorTelegram notificador = new NotificadorTelegram(telegram, repositorio,
            Clock.fixed(AGORA, ZoneOffset.UTC), new TelegramProperties(true, "t", "c", "https://x", 30, "dev", "Cryptooiabot"));

    private Alerta alerta;

    @BeforeEach
    void preparar() {
        when(telegram.ativo()).thenReturn(true);
        alerta = new Alerta("BTCUSDT", Movimento.CAIU, new BigDecimal("91500"), new BigDecimal("88645.2"),
                new BigDecimal("-3.12"), 60, AGORA.minusSeconds(5));
        when(repositorio.findById(7L)).thenReturn(Optional.of(alerta));
    }

    private static MovimentoRelevante evento(Long id, Instant detectadoEm) {
        return new MovimentoRelevante(id, "BTCUSDT", Movimento.CAIU, new BigDecimal("91500"), new BigDecimal("88645.2"),
                new BigDecimal("-3.12"), 60, detectadoEm, false);
    }

    @Test
    void enviaEMarcaComoNotificado() {
        notificador.notificar(evento(7L, AGORA.minusSeconds(5)));

        verify(telegram).enviar(anyString());
        assertThat(alerta.getNotificadoEm()).isEqualTo(AGORA);
        verify(repositorio).save(alerta);
    }

    @Test
    void alertaJaNotificadoNaoEReenviado() {
        alerta.marcarNotificado(AGORA.minusSeconds(1));

        notificador.notificar(evento(7L, AGORA.minusSeconds(5)));

        verify(telegram, never()).enviar(anyString());
    }

    @Test
    void alertaQueNaoEstaNoBancoNaoEEnviado() {
        notificador.notificar(evento(99L, AGORA));
        notificador.notificar(evento(null, AGORA));

        verify(telegram, never()).enviar(anyString());
    }

    @Test
    void alertaVelhoDemaisNaoEEnviado() {
        notificador.notificar(evento(7L, AGORA.minus(Duration.ofMinutes(31))));

        verify(telegram, never()).enviar(anyString());
        assertThat(alerta.getNotificadoEm()).isNull();
    }

    @Test
    void telegramDesligadoNaoFazNada() {
        when(telegram.ativo()).thenReturn(false);

        notificador.notificar(evento(7L, AGORA));

        verify(telegram, never()).enviar(anyString());
        verify(repositorio, never()).findById(any());
    }

    @Test
    void falhaDeEnvioSobeParaOErrorHandlerSemMarcar() {
        doThrow(new TelegramIndisponivelException("HTTP 502")).when(telegram).enviar(anyString());

        assertThatThrownBy(() -> notificador.notificar(evento(7L, AGORA))).isInstanceOf(TelegramIndisponivelException.class);

        assertThat(alerta.getNotificadoEm()).isNull();
        verify(repositorio, never()).save(any());
    }
}
