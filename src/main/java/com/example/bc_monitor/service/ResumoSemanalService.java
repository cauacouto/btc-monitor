package com.example.bc_monitor.service;

import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.client.TelegramClient.TelegramRecusouException;
import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.RespostaIA;
import com.example.bc_monitor.dto.ResumoMoeda;
import com.example.bc_monitor.entity.Publicacao;
import com.example.bc_monitor.enums.TipoPublicacao;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.MarcoRepository;
import com.example.bc_monitor.repository.PublicacaoRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Resumo da semana, domingo às 10h de Brasília (13:00 UTC): os 7 dias até sábado às 21h de Brasília
 * (domingo 00:00 UTC), no mesmo cartão do resumo diário.
 * <ol>
 *   <li>Já publicado neste domingo → nada a fazer (idempotente: o agendador chama às 13:00, 13:15 e 13:30).</li>
 *   <li>Só publica no domingo, entre 13:00 e 14:00 UTC.</li>
 *   <li>Moeda entra só com os 7 dias completos; nenhuma → tenta na próxima rodada.</li>
 *   <li>Grava {@code publicacao} só depois de enviar: falha de envio = nova tentativa.</li>
 * </ol>
 */
@Service
@Slf4j
public class ResumoSemanalService {

    private static final Duration HORARIO = Duration.ofHours(13);
    private static final Duration TOLERANCIA = Duration.ofHours(1);
    /** A partir da rodada das 13:30 aceita publicar sem todas as moedas. */
    private static final Duration ULTIMA_RODADA = Duration.ofMinutes(30);
    private static final int DIAS = 7;
    private static final int VELAS_4H = DIAS * 6;

    private final BinanceClient binance;
    private final AlertaRepository alertaRepository;
    private final MarcoRepository marcoRepository;
    private final PublicacaoRepository publicacaoRepository;
    private final RoteadorIA roteadorIA;
    private final TelegramClient telegram;
    private final Clock clock;
    private final List<String> simbolos;
    private final Metricas metricas;

    public ResumoSemanalService(BinanceClient binance, AlertaRepository alertaRepository,
                                MarcoRepository marcoRepository, PublicacaoRepository publicacaoRepository,
                                RoteadorIA roteadorIA, TelegramClient telegram, Clock clock,
                                @Value("${btc.coleta.simbolos}") List<String> simbolos, Metricas metricas) {
        this.binance = binance;
        this.alertaRepository = alertaRepository;
        this.marcoRepository = marcoRepository;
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
        if (publicacaoRepository.existsByTipoAndReferencia(TipoPublicacao.SEMANAL, dia)) {
            log.debug("resumo da semana de {} já foi publicado", dia);
            return false;
        }
        if (!telegram.ativo()) {
            log.warn("Telegram desligado: resumo da semana de {} não publicado", dia);
            return false;
        }
        Instant fim = dia.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant agora = clock.instant();
        Instant horario = fim.plus(HORARIO);
        if (dia.getDayOfWeek() != DayOfWeek.SUNDAY || agora.isBefore(horario) || !agora.isBefore(horario.plus(TOLERANCIA))) {
            log.warn("fora do horário do resumo da semana ({} às {}): não publicado", dia, agora);
            return false;
        }
        Instant inicio = fim.minus(Duration.ofDays(DIAS));
        LocalDate primeiroDia = dia.minusDays(DIAS);
        LocalDate ultimoDia = dia.minusDays(1);

        List<ResumoMoeda> moedas = coletar(inicio, fim);
        if (moedas.isEmpty()) {
            log.error("sem dados da Binance para a semana até {}: fica para a próxima rodada", ultimoDia);
            metricas.semanal(Metricas.SEM_DADOS);
            return false;
        }
        // faltando moeda (falha passageira da Binance), o "Melhor/Pior" pode sair errado: espera a próxima
        // rodada; na última (13:30) publica com o que tiver
        if (moedas.size() < simbolos.size() && agora.isBefore(horario.plus(ULTIMA_RODADA))) {
            log.warn("semana até {} com {} de {} moedas: espero a próxima rodada", ultimoDia, moedas.size(), simbolos.size());
            metricas.semanal(Metricas.SEM_DADOS);
            return false;
        }
        int alertas = (int) alertaRepository.countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(inicio, fim);
        int marcos = (int) marcoRepository.countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(inicio, fim);

        Optional<RespostaIA> ia = roteadorIA.gerar(MensagemSemanal.SISTEMA,
                MensagemSemanal.dadosParaIa(primeiroDia, ultimoDia, moedas, alertas, marcos));
        String analise = ia.map(RespostaIA::texto).orElse(null);

        String texto = enviar(primeiroDia, ultimoDia, moedas, alertas, marcos, analise);

        publicacaoRepository.save(new Publicacao(TipoPublicacao.SEMANAL, dia, texto,
                ia.map(RespostaIA::provedor).orElse(null), ia.map(RespostaIA::modelo).orElse(null), agora));
        metricas.semanal(Metricas.ENVIADO);
        log.info("resumo da semana {} a {} publicado ({} moedas, {} alertas, {} marcos, IA: {})", primeiroDia, ultimoDia,
                moedas.size(), alertas, marcos, ia.map(r -> r.provedor() + "/" + r.modelo()).orElse("indisponível"));
        return true;
    }

    /**
     * Imagem com a legenda completa, numa mensagem só; legenda grande demais → imagem com legenda curta e o
     * texto em seguida. Falha ao desenhar ou recusa da imagem → só texto, com os números. Telegram fora do
     * ar propaga: tenta de novo na próxima rodada.
     *
     * @return o texto enviado, para gravar
     */
    private String enviar(LocalDate primeiroDia, LocalDate ultimoDia, List<ResumoMoeda> moedas,
                          int alertas, int marcos, String analise) {
        byte[] png = desenhar(primeiroDia, ultimoDia, moedas, alertas);
        if (png != null) {
            String texto = MensagemSemanal.mensagem(primeiroDia, ultimoDia, moedas, alertas, marcos, analise, false);
            try {
                if (TelegramClient.tamanhoVisivel(texto) <= TelegramClient.LIMITE_LEGENDA) {
                    telegram.enviarFoto(png, texto);
                } else {
                    telegram.enviarFoto(png, MensagemSemanal.legendaImagem(primeiroDia, ultimoDia));
                    telegram.enviar(texto);
                }
                return texto;
            } catch (TelegramRecusouException e) {
                log.warn("Telegram recusou a imagem do resumo da semana, vai só texto: {}", e.getMessage());
            }
        }
        String soTexto = MensagemSemanal.mensagem(primeiroDia, ultimoDia, moedas, alertas, marcos, analise, true);
        telegram.enviar(soTexto);
        return soTexto;
    }

    private static byte[] desenhar(LocalDate primeiroDia, LocalDate ultimoDia, List<ResumoMoeda> moedas, int alertas) {
        try {
            String periodo = MensagemSemanal.legendaImagem(primeiroDia, ultimoDia).replaceAll(".*— ", "");
            return GraficoResumo.desenhar("Resumo da semana",
                    periodo + "  ·  até sábado 21h (Brasília)  ·  Binance, cotação em USDT",
                    moedas, "Alertas na semana ", alertas);
        } catch (RuntimeException | LinkageError e) {
            log.warn("não consegui desenhar a imagem do resumo da semana, vai só texto: {}", e.toString());
            return null;
        }
    }

    /** 7 candles diários fechados de cada moeda viram os números da semana; 42 de 4 h, o mini gráfico. */
    private List<ResumoMoeda> coletar(Instant inicio, Instant fim) {
        List<ResumoMoeda> moedas = new ArrayList<>();
        for (String simbolo : simbolos) {
            try {
                List<BinanceKline> dias = binance.buscarKlines(simbolo, "1d", inicio, DIAS);
                if (dias.size() != DIAS || !dias.getFirst().abertoEm().equals(inicio)
                        || !dias.getLast().fechadoEm().isBefore(fim)) {
                    log.warn("semana de {} incompleta ({} candles diários até {})", simbolo, dias.size(), fim);
                    continue;
                }
                moedas.add(new ResumoMoeda(simbolo,
                        dias.getFirst().abertura(),
                        dias.stream().map(BinanceKline::maxima).max(Comparator.naturalOrder()).orElseThrow(),
                        dias.stream().map(BinanceKline::minima).min(Comparator.naturalOrder()).orElseThrow(),
                        dias.getLast().fechamento(),
                        dias.stream().map(BinanceKline::volumeQuote).reduce(BigDecimal.ZERO, BigDecimal::add),
                        fechamentos4h(simbolo, inicio, fim)));
            } catch (RestClientException e) {
                log.warn("falha ao buscar a semana de {}: {}", simbolo, e.getMessage());
            }
        }
        return moedas;
    }

    /** Mini gráfico da semana; falha aqui não tira a moeda do resumo, só deixa o gráfico vazio. */
    private List<BigDecimal> fechamentos4h(String simbolo, Instant inicio, Instant fim) {
        try {
            return binance.buscarKlines(simbolo, "4h", inicio, VELAS_4H).stream()
                    .filter(k -> k.abertoEm().isBefore(fim))
                    .map(BinanceKline::fechamento)
                    .toList();
        } catch (RestClientException e) {
            log.warn("sem velas de 4 h de {} para o gráfico da semana: {}", simbolo, e.getMessage());
            return List.of();
        }
    }
}
