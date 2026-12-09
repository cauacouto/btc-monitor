package com.example.bc_monitor.service;

import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.client.TelegramClient.TelegramRecusouException;
import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.RespostaIA;
import com.example.bc_monitor.dto.ResumoMoeda;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.entity.ResumoDiario;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.ResumoDiarioRepository;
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
 * Monta e envia o resumo de um dia UTC fechado (= 21h às 21h de Brasília, o candle diário da Binance).
 * <ol>
 *   <li>Já existe resumo do dia → nada a fazer (idempotente: o agendador pode chamar várias vezes).</li>
 *   <li>Números do backend: candle 1d + 24 candles 1h de cada moeda, e os alertas do dia.</li>
 *   <li>IA escreve só a análise; se nenhum provedor responder, o resumo sai sem ela.</li>
 *   <li>Imagem com os números + mensagem com a análise. Se a imagem falhar, os números vão no texto.</li>
 *   <li>Grava {@code resumo_diario} só depois de enviar: falha de envio = nova tentativa na próxima rodada.</li>
 * </ol>
 */
@Service
@Slf4j
public class ResumoDiarioService {

    private final BinanceClient binance;
    private final AlertaRepository alertaRepository;
    private final ResumoDiarioRepository resumoRepository;
    private final RoteadorIA roteadorIA;
    private final TelegramClient telegram;
    private final Clock clock;
    private final List<String> simbolos;
    private final Metricas metricas;

    public ResumoDiarioService(BinanceClient binance, AlertaRepository alertaRepository,
                               ResumoDiarioRepository resumoRepository, RoteadorIA roteadorIA,
                               TelegramClient telegram, Clock clock,
                               @Value("${btc.coleta.simbolos}") List<String> simbolos, Metricas metricas) {
        this.binance = binance;
        this.alertaRepository = alertaRepository;
        this.resumoRepository = resumoRepository;
        this.roteadorIA = roteadorIA;
        this.telegram = telegram;
        this.clock = clock;
        this.simbolos = List.copyOf(simbolos);
        this.metricas = metricas;
        metricas.registrarResumoPendente(() -> !resumoRepository.existsByData(ontem()));
    }

    /** Último dia UTC completo. */
    public LocalDate ontem() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).minusDays(1);
    }

    /** @return true se enviou agora; false se já existia ou ainda não dá para gerar */
    public synchronized boolean gerar(LocalDate dia) {
        if (resumoRepository.existsByData(dia)) {
            log.debug("resumo de {} já foi enviado", dia);
            return false;
        }
        if (!telegram.ativo()) {
            log.warn("Telegram desligado: resumo de {} não gerado", dia);
            return false;
        }
        Instant inicio = dia.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant fim = inicio.plus(Duration.ofDays(1));
        if (clock.instant().isBefore(fim)) {
            log.warn("dia {} ainda não fechou, resumo adiado", dia);
            return false;
        }

        List<ResumoMoeda> moedas = coletar(inicio, fim);
        if (moedas.isEmpty()) {
            log.error("sem dados da Binance para {}: resumo fica para a próxima rodada", dia);
            metricas.resumo(Metricas.SEM_DADOS);
            return false;
        }
        List<Alerta> alertas = alertaRepository
                .findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(inicio, fim);

        Optional<RespostaIA> ia = roteadorIA.gerar(MensagemResumo.SISTEMA, MensagemResumo.dadosParaIa(dia, moedas, alertas));
        String analise = ia.map(RespostaIA::texto).orElse(null);

        String texto = enviar(dia, moedas, alertas, analise);

        Instant agora = clock.instant();
        ResumoDiario resumo = new ResumoDiario(dia,
                ia.map(RespostaIA::provedor).orElse(null),
                ia.map(RespostaIA::modelo).orElse(null),
                texto, agora);
        resumo.marcarEnviado(agora);
        resumoRepository.save(resumo);
        metricas.resumo(Metricas.ENVIADO);
        log.info("resumo de {} enviado ({} moedas, {} alertas, IA: {})", dia, moedas.size(), alertas.size(),
                ia.map(r -> r.provedor() + "/" + r.modelo()).orElse("indisponível"));
        return true;
    }

    /**
     * Imagem com o resumo inteiro na legenda, numa mensagem só. Se o texto passar do limite de
     * legenda, a imagem vai com legenda curta e o texto logo depois. Falha ao desenhar ou recusa
     * da imagem → só texto, com os números. Telegram fora do ar propaga: tenta de novo depois.
     *
     * @return o texto que foi enviado, para gravar
     */
    private String enviar(LocalDate dia, List<ResumoMoeda> moedas, List<Alerta> alertas, String analise) {
        byte[] png = desenhar(dia, moedas, alertas.size());
        if (png != null) {
            String texto = MensagemResumo.mensagem(dia, moedas, alertas, analise, false);
            try {
                if (TelegramClient.tamanhoVisivel(texto) <= TelegramClient.LIMITE_LEGENDA) {
                    telegram.enviarFoto(png, texto);
                } else {
                    telegram.enviarFoto(png, MensagemResumo.legendaImagem(dia));
                    telegram.enviar(texto);
                }
                return texto;
            } catch (TelegramRecusouException e) {
                log.warn("Telegram recusou a imagem do resumo, vai só texto: {}", e.getMessage());
            }
        }
        String soTexto = MensagemResumo.mensagem(dia, moedas, alertas, analise, true);
        telegram.enviar(soTexto);
        return soTexto;
    }

    private static byte[] desenhar(LocalDate dia, List<ResumoMoeda> moedas, int alertas) {
        try {
            return GraficoResumo.desenhar(dia, moedas, alertas);
        } catch (RuntimeException | LinkageError e) {
            log.warn("não consegui desenhar a imagem do resumo, vai só texto: {}", e.toString());
            return null;
        }
    }

    private List<ResumoMoeda> coletar(Instant inicio, Instant fim) {
        List<ResumoMoeda> moedas = new ArrayList<>();
        for (String simbolo : simbolos) {
            try {
                List<BinanceKline> diarios = binance.buscarKlines(simbolo, "1d", inicio, 1);
                if (diarios.isEmpty() || !diarios.getFirst().abertoEm().equals(inicio)
                        || !diarios.getFirst().fechadoEm().isBefore(fim)) {
                    log.warn("candle diário de {} em {} não encontrado ou não fechado", simbolo, inicio);
                    continue;
                }
                List<BinanceKline> horarios = binance.buscarKlines(simbolo, "1h", inicio, 24).stream()
                        .filter(k -> k.abertoEm().isBefore(fim))
                        .toList();
                moedas.add(ResumoMoeda.de(simbolo, diarios.getFirst(), horarios));
            } catch (RestClientException e) {
                log.warn("falha ao buscar candles de {}: {}", simbolo, e.getMessage());
            }
        }
        return moedas;
    }
}
