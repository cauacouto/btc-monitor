package com.example.bc_monitor.service;

import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.dto.BinanceTicker24h;
import com.example.bc_monitor.dto.PrecoColetado;
import com.example.bc_monitor.producer.PrecoProducer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

@Service
@Slf4j
public class ColetaService {

    private final BinanceClient binanceClient;
    private final Clock clock;
    private final List<String> simbolos;
    private final PrecoProducer precoProducer;
    private final Metricas metricas;

    public ColetaService(BinanceClient binanceClient, Clock clock,
                         @Value("${btc.coleta.simbolos}") List<String> simbolos,
                         PrecoProducer precoProducer, Metricas metricas) {
        this.binanceClient = binanceClient;
        this.clock = clock;
        this.simbolos = List.copyOf(simbolos);
        this.precoProducer = precoProducer;
        this.metricas = metricas;
    }

    public void coletar() {
        List<BinanceTicker24h> tickers;
        try {
            tickers = binanceClient.buscarTickers(simbolos);
        } catch (RestClientException e) {
            log.warn("falha ao coletar {}: {}", simbolos, e.getMessage());
            metricas.coleta(Metricas.FALHA);
            return;
        }

        if (tickers.isEmpty()) {
            log.warn("binance respondeu sem corpo para {}", simbolos);
            metricas.coleta(Metricas.VAZIA);
            return;
        }

        // um horário só para a rodada inteira: as moedas da mesma coleta ficam comparáveis
        Instant coletadoEm = Instant.now(clock);
        for (BinanceTicker24h ticker : tickers) {
            publicar(ticker, coletadoEm);
        }
        metricas.coleta(Metricas.SUCESSO);
    }

    private void publicar(BinanceTicker24h ticker, Instant coletadoEm) {
        if (ticker.symbol() == null || ticker.lastPrice() == null || ticker.priceChangePercent() == null) {
            log.warn("ticker incompleto da binance: {}", ticker);
            return;
        }
        try {
            PrecoColetado preco = new PrecoColetado(
                    ticker.symbol(),
                    new BigDecimal(ticker.lastPrice()),
                    new BigDecimal(ticker.priceChangePercent()),
                    coletadoEm,
                    ticker.quoteVolume() == null ? null : new BigDecimal(ticker.quoteVolume())
            );

            if (preco.preco().compareTo(BigDecimal.ZERO) <= 0) {
                log.warn("preço inválido para {}: {}", ticker.symbol(), preco.preco());
                return;
            }

            log.info("preço coletado: {}", preco);
            metricas.preco(preco.simbolo(), preco.preco());
            precoProducer.publicar(preco);
        } catch (NumberFormatException e) {
            // um ticker malformado não impede a publicação dos outros
            log.error("formato inesperado da binance para {}", ticker.symbol(), e);
        }
    }
}
