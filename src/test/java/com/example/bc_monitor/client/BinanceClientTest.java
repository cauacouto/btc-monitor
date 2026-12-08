package com.example.bc_monitor.client;

import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.BinanceTicker24h;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class BinanceClientTest {

    private MockRestServiceServer servidor;
    private BinanceClient cliente;

    @BeforeEach
    void preparar() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.binance.com");
        servidor = MockRestServiceServer.bindTo(builder).build();
        cliente = new BinanceClient(builder.build());
    }

    /** Compara a URL já decodificada: a codificação dos colchetes e aspas é detalhe do RestClient. */
    private static String decodificada(org.springframework.http.client.ClientHttpRequest pedido) {
        return URLDecoder.decode(pedido.getURI().toString(), StandardCharsets.UTF_8);
    }

    @Test
    void buscaVariosSimbolosNumaChamadaSo() {
        servidor.expect(pedido -> assertThat(decodificada(pedido))
                        .isEqualTo("https://api.binance.com/api/v3/ticker/24hr?symbols=[\"BTCUSDT\",\"ETHUSDT\"]"))
                .andRespond(withSuccess("""
                        [{"symbol":"BTCUSDT","lastPrice":"91500.10","priceChangePercent":"-1.20","quoteVolume":"123.4","count":9},
                         {"symbol":"ETHUSDT","lastPrice":"3051.90","priceChangePercent":"0.50","quoteVolume":"56.7"}]""",
                        MediaType.APPLICATION_JSON));

        List<BinanceTicker24h> tickers = cliente.buscarTickers(List.of("BTCUSDT", "ETHUSDT"));

        assertThat(tickers).containsExactly(
                new BinanceTicker24h("BTCUSDT", "91500.10", "-1.20", "123.4"),
                new BinanceTicker24h("ETHUSDT", "3051.90", "0.50", "56.7"));
        servidor.verify();
    }

    @Test
    void simboloInexistenteRecusaAChamada() {
        servidor.expect(pedido -> { }).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"code\":-1121,\"msg\":\"Invalid symbol.\"}"));

        assertThatThrownBy(() -> cliente.buscarTickers(List.of("NAOEXISTE")))
                .isInstanceOf(HttpClientErrorException.BadRequest.class);
    }

    @Test
    void leCandlesPosicionaisDaBinance() {
        servidor.expect(pedido -> assertThat(decodificada(pedido)).isEqualTo(
                        "https://api.binance.com/api/v3/klines?symbol=SOLUSDT&interval=1d&startTime=1796515200000&limit=1"))
                .andRespond(withSuccess("""
                        [[1796515200000,"56.62000000","63.00000000","56.49000000","61.20000000","5811763.607",
                          1796601599999,"350156091.86819000",861370,"2708079.039","163234557.419","0"]]""",
                        MediaType.APPLICATION_JSON));

        List<BinanceKline> candles = cliente.buscarKlines("SOLUSDT", "1d", Instant.ofEpochMilli(1796515200000L), 1);

        assertThat(candles).containsExactly(new BinanceKline(
                Instant.ofEpochMilli(1796515200000L),
                new BigDecimal("56.62000000"),
                new BigDecimal("63.00000000"),
                new BigDecimal("56.49000000"),
                new BigDecimal("61.20000000"),
                Instant.ofEpochMilli(1796601599999L),
                new BigDecimal("350156091.86819000")));
    }
}
