package com.example.bc_monitor.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.dto.BinanceTicker24h;
import com.example.bc_monitor.dto.PrecoColetado;
import com.example.bc_monitor.producer.PrecoProducer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.client.ResourceAccessException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ColetaServiceTest {

    private static final Instant AGORA = Instant.parse("2026-12-07T15:00:00Z");
    private static final List<String> SIMBOLOS = List.of("BTCUSDT", "ETHUSDT", "SOLUSDT");

    private final BinanceClient binance = mock(BinanceClient.class);
    private final PrecoProducer producer = mock(PrecoProducer.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ColetaService service =
            new ColetaService(binance, Clock.fixed(AGORA, ZoneOffset.UTC), SIMBOLOS, producer, new Metricas(registry));

    private double coletas(String resultado) {
        return registry.counter("btc.coletas", "resultado", resultado).count();
    }

    private List<PrecoColetado> publicados(int quantos) {
        ArgumentCaptor<PrecoColetado> captor = ArgumentCaptor.forClass(PrecoColetado.class);
        verify(producer, times(quantos)).publicar(captor.capture());
        return captor.getAllValues();
    }

    @Test
    void publicaCadaMoedaComOMesmoHorarioDaRodada() {
        when(binance.buscarTickers(SIMBOLOS)).thenReturn(List.of(
                new BinanceTicker24h("BTCUSDT", "91500.10", "-1.20", "1850000000"),
                new BinanceTicker24h("ETHUSDT", "3051.90", "0.50", null)));

        service.coletar();

        assertThat(publicados(2)).containsExactly(
                new PrecoColetado("BTCUSDT", new BigDecimal("91500.10"), new BigDecimal("-1.20"), AGORA, new BigDecimal("1850000000")),
                new PrecoColetado("ETHUSDT", new BigDecimal("3051.90"), new BigDecimal("0.50"), AGORA, null));
        assertThat(coletas(Metricas.SUCESSO)).isEqualTo(1);
        assertThat(registry.get("btc.preco").tag("simbolo", "BTCUSDT").gauge().value()).isEqualTo(91500.10);
    }

    @Test
    void tickerRuimNaoImpedeOsOutros() {
        when(binance.buscarTickers(SIMBOLOS)).thenReturn(List.of(
                new BinanceTicker24h("BTCUSDT", null, "1.0", "1"),          // incompleto
                new BinanceTicker24h("ETHUSDT", "abc", "1.0", "1"),         // número malformado
                new BinanceTicker24h("XRPUSDT", "0", "1.0", "1"),           // preço inválido
                new BinanceTicker24h("SOLUSDT", "146.80", "4.67", "410")));

        service.coletar();

        assertThat(publicados(1)).extracting(PrecoColetado::simbolo).containsExactly("SOLUSDT");
    }

    @Test
    void binanceForaDoArNaoPublicaNada() {
        when(binance.buscarTickers(SIMBOLOS)).thenThrow(new ResourceAccessException("timeout"));

        service.coletar();

        verify(producer, never()).publicar(any());
        assertThat(coletas(Metricas.FALHA)).isEqualTo(1);
        assertThat(coletas(Metricas.SUCESSO)).isZero();
    }

    @Test
    void respostaVaziaNaoPublicaNada() {
        when(binance.buscarTickers(SIMBOLOS)).thenReturn(List.of());

        service.coletar();

        verify(producer, never()).publicar(any());
    }
}
