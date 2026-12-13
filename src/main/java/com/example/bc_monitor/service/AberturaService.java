package com.example.bc_monitor.service;

import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.dto.AberturaMoeda;
import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.RespostaIA;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.entity.Publicacao;
import com.example.bc_monitor.enums.TipoPublicacao;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.PublicacaoRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Abertura do dia, às 9h de Brasília (12:00 UTC): preço das moedas, variação desde as 21h (abertura
 * do candle diário da Binance), alertas da madrugada e uma frase da IA.
 * <ol>
 *   <li>Já publicada no dia → nada a fazer (idempotente: o agendador chama às 12:00, 12:15 e 12:30).</li>
 *   <li>Só publica entre 12:00 e 13:00 UTC: abertura das 9h fora de hora não faz sentido.</li>
 *   <li>Grava {@code publicacao} só depois de enviar: falha de envio = nova tentativa na próxima rodada.</li>
 * </ol>
 */
@Service
@Slf4j
public class AberturaService {

    private static final Duration HORARIO = Duration.ofHours(12);
    private static final Duration TOLERANCIA = Duration.ofHours(1);

    private final BinanceClient binance;
    private final AlertaRepository alertaRepository;
    private final PublicacaoRepository publicacaoRepository;
    private final RoteadorIA roteadorIA;
    private final TelegramClient telegram;
    private final Clock clock;
    private final List<String> simbolos;
    private final Metricas metricas;

    public AberturaService(BinanceClient binance, AlertaRepository alertaRepository,
                           PublicacaoRepository publicacaoRepository, RoteadorIA roteadorIA,
                           TelegramClient telegram, Clock clock,
                           @Value("${btc.coleta.simbolos}") List<String> simbolos, Metricas metricas) {
        this.binance = binance;
        this.alertaRepository = alertaRepository;
        this.publicacaoRepository = publicacaoRepository;
        this.roteadorIA = roteadorIA;
        this.telegram = telegram;
        this.clock = clock;
        this.simbolos = List.copyOf(simbolos);
        this.metricas = metricas;
    }

    /** Data UTC de agora. */
    public LocalDate hoje() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** @return true se enviou agora; false se já tinha saído, está fora de hora ou faltaram dados */
    public synchronized boolean publicar(LocalDate dia) {
        if (publicacaoRepository.existsByTipoAndReferencia(TipoPublicacao.ABERTURA, dia)) {
            log.debug("abertura de {} já foi publicada", dia);
            return false;
        }
        if (!telegram.ativo()) {
            log.warn("Telegram desligado: abertura de {} não publicada", dia);
            return false;
        }
        Instant inicioDoDia = dia.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant agora = clock.instant();
        Instant horario = inicioDoDia.plus(HORARIO);
        if (agora.isBefore(horario) || !agora.isBefore(horario.plus(TOLERANCIA))) {
            log.warn("fora do horário da abertura de {} ({}): não publicada", dia, agora);
            return false;
        }

        List<AberturaMoeda> moedas = coletar(inicioDoDia);
        if (moedas.isEmpty()) {
            log.error("sem dados da Binance para a abertura de {}: fica para a próxima rodada", dia);
            metricas.abertura(Metricas.SEM_DADOS);
            return false;
        }
        List<Alerta> alertas = alertaRepository
                .findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(inicioDoDia, agora);

        Optional<RespostaIA> ia = roteadorIA.gerar(MensagemAbertura.SISTEMA,
                MensagemAbertura.dadosParaIa(dia, moedas, alertas));
        String texto = MensagemAbertura.mensagem(dia, moedas, alertas, ia.map(RespostaIA::texto).orElse(null));

        telegram.enviar(texto);

        publicacaoRepository.save(new Publicacao(TipoPublicacao.ABERTURA, dia, texto,
                ia.map(RespostaIA::provedor).orElse(null), ia.map(RespostaIA::modelo).orElse(null), agora));
        metricas.abertura(Metricas.ENVIADO);
        log.info("abertura de {} publicada ({} moedas, {} alertas, IA: {})", dia, moedas.size(), alertas.size(),
                ia.map(r -> r.provedor() + "/" + r.modelo()).orElse("indisponível"));
        return true;
    }

    /** Candle diário aberto às 00:00 UTC: abertura = preço das 21h de Brasília, fechamento = agora. */
    private List<AberturaMoeda> coletar(Instant inicioDoDia) {
        List<AberturaMoeda> moedas = new ArrayList<>();
        for (String simbolo : simbolos) {
            try {
                List<BinanceKline> candles = binance.buscarKlines(simbolo, "1d", inicioDoDia, 1);
                if (candles.isEmpty() || !candles.getFirst().abertoEm().equals(inicioDoDia)
                        || candles.getFirst().abertura().signum() <= 0) {
                    log.warn("candle diário de {} em {} ausente ou inválido", simbolo, inicioDoDia);
                    continue;
                }
                BinanceKline candle = candles.getFirst();
                moedas.add(new AberturaMoeda(simbolo, candle.abertura(), candle.fechamento()));
            } catch (RestClientException e) {
                log.warn("falha ao buscar o candle diário de {}: {}", simbolo, e.getMessage());
            }
        }
        return moedas;
    }
}
