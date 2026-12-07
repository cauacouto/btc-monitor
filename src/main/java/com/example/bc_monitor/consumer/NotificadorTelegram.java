package com.example.bc_monitor.consumer;

import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.config.TelegramProperties;
import com.example.bc_monitor.dto.MovimentoRelevante;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.service.MensagemAlerta;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Consome btc.alertas e manda cada alerta para o Telegram.
 * A linha em {@code alerta} é a fonte da verdade: alerta já notificado (reentrega do Kafka)
 * ou que não existe mais no banco é ignorado. Falha de envio sobe para o error handler da
 * factory, que tenta de novo.
 */
@Component
@Slf4j
public class NotificadorTelegram {

    private final TelegramClient telegram;
    private final AlertaRepository alertaRepository;
    private final Clock clock;
    private final Duration idadeMaxima;

    public NotificadorTelegram(TelegramClient telegram, AlertaRepository alertaRepository, Clock clock,
                               TelegramProperties props) {
        this.telegram = telegram;
        this.alertaRepository = alertaRepository;
        this.clock = clock;
        this.idadeMaxima = Duration.ofMinutes(props.idadeMaximaAlertaMinutos());
    }

    @EventListener(ApplicationReadyEvent.class)
    public void avisarSeDesligado() {
        if (!telegram.ativo()) {
            log.warn("Telegram desligado: alertas não serão enviados (confira telegram.enabled, TELEGRAM_BOT_TOKEN e TELEGRAM_CHAT_ID)");
        }
    }

    @KafkaListener(
            topics = "${btc.topicos.alertas}",
            groupId = "notificador-telegram",
            containerFactory = "alertaListenerContainerFactory"
    )
    public void notificar(MovimentoRelevante evento) {
        if (!telegram.ativo()) {
            return;
        }

        Optional<Alerta> encontrado = evento.alertaId() == null
                ? Optional.empty()
                : alertaRepository.findById(evento.alertaId());
        if (encontrado.isEmpty()) {
            log.warn("alerta {} de {} não está no banco, não envio", evento.alertaId(), evento.simbolo());
            return;
        }
        Alerta alerta = encontrado.get();
        if (alerta.getNotificadoEm() != null) {
            log.debug("alerta {} já foi notificado em {}", alerta.getId(), alerta.getNotificadoEm());
            return;
        }

        Instant agora = clock.instant();
        if (Duration.between(evento.detectadoEm(), agora).compareTo(idadeMaxima) > 0) {
            log.info("alerta {} de {} é de {} — velho demais, não envio", alerta.getId(), evento.simbolo(), evento.detectadoEm());
            return;
        }

        telegram.enviar(MensagemAlerta.formatar(evento));
        alerta.marcarNotificado(agora);
        alertaRepository.save(alerta);
        log.info("alerta {} de {} enviado ao Telegram", alerta.getId(), evento.simbolo());
    }
}
