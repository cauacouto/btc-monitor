package com.example.bc_monitor.consumer;

import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.config.AlertaProperties;
import com.example.bc_monitor.config.TelegramProperties;
import com.example.bc_monitor.dto.MarcoAtingido;
import com.example.bc_monitor.entity.Marco;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.MarcoRepository;
import com.example.bc_monitor.service.MensagemMarco;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Manda ao Telegram os marcos publicados em btc.marcos, com as mesmas proteções do
 * {@link NotificadorTelegram}: marco fora do banco ou já notificado não sai, evento velho é descartado.
 * Confere de novo o alerta de movimento: quando a mesma leitura dispara o alerta de 2% e o marco, os dois
 * detectores rodam em paralelo e o de marco pode ter consultado antes de o alerta ser gravado.
 */
@Component
@Slf4j
public class NotificadorMarco {

    private final TelegramClient telegram;
    private final MarcoRepository marcoRepository;
    private final AlertaRepository alertaRepository;
    private final AlertaProperties alertaProperties;
    private final Clock clock;
    private final Duration idadeMaxima;

    public NotificadorMarco(TelegramClient telegram, MarcoRepository marcoRepository, AlertaRepository alertaRepository,
                            AlertaProperties alertaProperties, Clock clock, TelegramProperties props) {
        this.telegram = telegram;
        this.marcoRepository = marcoRepository;
        this.alertaRepository = alertaRepository;
        this.alertaProperties = alertaProperties;
        this.clock = clock;
        this.idadeMaxima = Duration.ofMinutes(props.idadeMaximaAlertaMinutos());
    }

    @KafkaListener(
            topics = "${btc.topicos.marcos}",
            groupId = "notificador-marco",
            containerFactory = "marcoListenerContainerFactory"
    )
    public void notificar(MarcoAtingido evento) {
        if (!telegram.ativo()) {
            return;
        }

        Optional<Marco> encontrado = evento.marcoId() == null
                ? Optional.empty()
                : marcoRepository.findById(evento.marcoId());
        if (encontrado.isEmpty()) {
            log.warn("marco {} de {} não está no banco, não envio", evento.marcoId(), evento.simbolo());
            return;
        }
        Marco marco = encontrado.get();
        if (marco.getNotificadoEm() != null) {
            log.debug("marco {} já foi notificado em {}", marco.getId(), marco.getNotificadoEm());
            return;
        }

        Instant agora = clock.instant();
        if (Duration.between(evento.detectadoEm(), agora).compareTo(idadeMaxima) > 0) {
            log.info("marco {} de {} é de {} — velho demais, não envio", marco.getId(), evento.simbolo(), evento.detectadoEm());
            return;
        }

        if (alertaRepository.existsBySimboloAndDirecaoAndDetectadoEmAfter(evento.simbolo(), evento.direcao(),
                evento.detectadoEm().minus(alertaProperties.janela()))) {
            log.info("marco {} de {} não enviado: o alerta de movimento já avisou o mesmo movimento",
                    marco.getId(), evento.simbolo());
            return;
        }

        telegram.enviar(MensagemMarco.formatar(evento));
        marco.marcarNotificado(agora);
        marcoRepository.save(marco);
        log.info("marco {} de {} enviado ao Telegram", marco.getId(), evento.simbolo());
    }
}
