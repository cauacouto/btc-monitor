package com.example.bc_monitor.client;

import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.BinanceTicker24h;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

@Component
public class BinanceClient {

    private final RestClient restClient;

    @Autowired
    public BinanceClient(RestClient.Builder builder,
                         @Value("${binance.base-url}") String baseUrl) {

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(5));

        this.restClient = builder
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    /** Para teste: recebe o RestClient já ligado a um servidor falso. */
    BinanceClient(RestClient restClient) {
        this.restClient = restClient;
    }

    /**
     * Busca o ticker 24 h de vários símbolos numa chamada só.
     * A Binance espera {@code symbols=["BTCUSDT","ETHUSDT"]}; o RestClient codifica os colchetes e aspas.
     * Um símbolo inexistente faz a Binance recusar a chamada inteira (HTTP 400).
     */
    public List<BinanceTicker24h> buscarTickers(List<String> simbolos) {
        String parametro = simbolos.stream()
                .map(simbolo -> "\"" + simbolo + "\"")
                .collect(Collectors.joining(",", "[", "]"));

        BinanceTicker24h[] tickers = restClient.get()
                .uri("/api/v3/ticker/24hr?symbols={simbolos}", parametro)
                .retrieve()
                .body(BinanceTicker24h[].class);

        return tickers == null ? List.of() : List.of(tickers);
    }

    /**
     * Candles de um símbolo, do mais antigo para o mais novo. O último costuma estar
     * em aberto (fechadoEm no futuro): quem chama decide se usa ou não.
     */
    public List<BinanceKline> buscarKlines(String simbolo, String intervalo, int limite) {
        List<List<Object>> linhas = restClient.get()
                .uri("/api/v3/klines?symbol={simbolo}&interval={intervalo}&limit={limite}", simbolo, intervalo, limite)
                .retrieve()
                .body(new ParameterizedTypeReference<List<List<Object>>>() { });

        return linhas == null ? List.of() : linhas.stream().map(BinanceKline::deLinha).toList();
    }

    /** Candles a partir de {@code inicio} (inclusive): usado para buscar um dia fechado específico. */
    public List<BinanceKline> buscarKlines(String simbolo, String intervalo, Instant inicio, int limite) {
        List<List<Object>> linhas = restClient.get()
                .uri("/api/v3/klines?symbol={simbolo}&interval={intervalo}&startTime={inicio}&limit={limite}",
                        simbolo, intervalo, inicio.toEpochMilli(), limite)
                .retrieve()
                .body(new ParameterizedTypeReference<List<List<Object>>>() { });

        return linhas == null ? List.of() : linhas.stream().map(BinanceKline::deLinha).toList();
    }
}
