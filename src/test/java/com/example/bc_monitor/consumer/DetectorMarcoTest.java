package com.example.bc_monitor.consumer;

import com.example.bc_monitor.config.AlertaProperties;
import com.example.bc_monitor.config.MarcoProperties;
import com.example.bc_monitor.dto.MarcoAtingido;
import com.example.bc_monitor.dto.PrecoColetado;
import com.example.bc_monitor.entity.Marco;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.producer.MarcoProducer;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.MarcoRepository;
import com.example.bc_monitor.service.Metricas;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DetectorMarcoTest {

    private static final Instant AGORA = Instant.parse("2026-12-14T15:00:00Z");
    private static final String BTC = "BTCUSDT";

    private final MarcoProperties marcoProps = new MarcoProperties(Map.of(BTC, new BigDecimal("1000")), 24);
    // janela 60 min, limiar 2%, cooldown 60 min, reforço 2x, atraso máximo 120 s
    private final AlertaProperties alertaProps = new AlertaProperties(60, 240, new BigDecimal("2"), 120,
            Map.of(), new AlertaProperties.Manada("BTCUSDT", 60, new BigDecimal("1.5")));
    private final MarcoRepository marcos = mock(MarcoRepository.class);
    private final AlertaRepository alertas = mock(AlertaRepository.class);
    private final MarcoProducer producer = mock(MarcoProducer.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final DetectorMarco detector = new DetectorMarco(marcoProps, alertaProps, marcos, alertas, producer,
            Clock.fixed(AGORA, ZoneOffset.UTC), new Metricas(registry));

    @BeforeEach
    void preparar() {
        when(marcos.save(any(Marco.class))).thenAnswer(chamada -> chamada.getArgument(0));
    }

    private static PrecoColetado leitura(String simbolo, String preco, Instant quando) {
        return new PrecoColetado(simbolo, new BigDecimal(preco), BigDecimal.ZERO, quando, null);
    }

    private static PrecoColetado leitura(String preco, Instant quando) {
        return leitura(BTC, preco, quando);
    }

    @Test
    void primeiraLeituraSoRegistra() {
        detector.analisar(leitura("48010", AGORA));

        verifyNoInteractions(producer);
        verify(marcos, never()).save(any());
    }

    @Test
    void cruzamentoPublicaEGrava() {
        detector.analisar(leitura("47990", AGORA.minusSeconds(60)));
        detector.analisar(leitura("48010", AGORA));

        ArgumentCaptor<Marco> salvo = ArgumentCaptor.forClass(Marco.class);
        verify(marcos).save(salvo.capture());
        assertThat(salvo.getValue().getSimbolo()).isEqualTo(BTC);
        assertThat(salvo.getValue().getValor()).isEqualByComparingTo("48000");
        assertThat(salvo.getValue().getDirecao()).isEqualTo(Movimento.SUBIU);
        assertThat(salvo.getValue().getPrecoAtual()).isEqualByComparingTo("48010");
        assertThat(salvo.getValue().getDetectadoEm()).isEqualTo(AGORA);

        ArgumentCaptor<MarcoAtingido> evento = ArgumentCaptor.forClass(MarcoAtingido.class);
        verify(producer).publicar(evento.capture());
        assertThat(evento.getValue().simbolo()).isEqualTo(BTC);
        assertThat(evento.getValue().valor()).isEqualByComparingTo("48000");
        assertThat(evento.getValue().direcao()).isEqualTo(Movimento.SUBIU);
        assertThat(evento.getValue().precoAtual()).isEqualByComparingTo("48010");
        assertThat(evento.getValue().detectadoEm()).isEqualTo(AGORA);
        assertThat(registry.counter("btc.marcos", "simbolo", BTC, "direcao", "SUBIU").count()).isEqualTo(1);
    }

    @Test
    void naoRepeteOMesmoMarcoEm24h() {
        when(marcos.existsBySimboloAndValorAndDetectadoEmAfter(eq(BTC), argThat(v -> v.compareTo(new BigDecimal("48000")) == 0),
                eq(AGORA.minus(Duration.ofHours(24))))).thenReturn(true);

        detector.analisar(leitura("47990", AGORA.minusSeconds(60)));
        detector.analisar(leitura("48010", AGORA));

        verifyNoInteractions(producer);
        verify(marcos, never()).save(any());
    }

    @Test
    void naoRepeteOAlertaDe2PorCento() {
        when(alertas.existsBySimboloAndDirecaoAndDetectadoEmAfter(BTC, Movimento.SUBIU, AGORA.minus(Duration.ofMinutes(60))))
                .thenReturn(true);

        detector.analisar(leitura("47990", AGORA.minusSeconds(60)));
        detector.analisar(leitura("48010", AGORA));

        verifyNoInteractions(producer);
        verify(marcos, never()).save(any());
    }

    @Test
    void leituraAtrasadaAtualizaMasNaoAnuncia() {
        detector.analisar(leitura("47990", AGORA.minus(Duration.ofMinutes(10))));
        detector.analisar(leitura("48010", AGORA.minus(Duration.ofMinutes(5))));
        detector.analisar(leitura("48020", AGORA));

        verifyNoInteractions(producer);
        verify(marcos, never()).save(any());
    }

    @Test
    void buracoNaColetaSoRegistra() {
        // a última leitura é de 10 min atrás (Binance fora, restart): o cruzamento aconteceu em algum
        // momento do buraco, então não é anunciado
        detector.analisar(leitura("47990", AGORA.minus(Duration.ofMinutes(10))));
        detector.analisar(leitura("48010", AGORA));

        verifyNoInteractions(producer);
        verify(marcos, never()).save(any());
    }

    @Test
    void leituraForaDeOrdemEIgnorada() {
        detector.analisar(leitura("47990", AGORA));
        detector.analisar(leitura("48010", AGORA.minusSeconds(30)));

        verifyNoInteractions(producer);
        verify(marcos, never()).save(any());
    }

    @Test
    void moedaSemDegrauEIgnorada() {
        detector.analisar(leitura("DOGEUSDT", "0.10", AGORA.minusSeconds(60)));
        detector.analisar(leitura("DOGEUSDT", "0.20", AGORA));

        verifyNoInteractions(producer, marcos, alertas);
    }

    @Test
    void quedaPublicaComDirecaoCaiu() {
        detector.analisar(leitura("48010", AGORA.minusSeconds(60)));
        detector.analisar(leitura("47990", AGORA));

        ArgumentCaptor<MarcoAtingido> evento = ArgumentCaptor.forClass(MarcoAtingido.class);
        verify(producer).publicar(evento.capture());
        assertThat(evento.getValue().direcao()).isEqualTo(Movimento.CAIU);
        assertThat(evento.getValue().valor()).isEqualByComparingTo("48000");
        verify(alertas).existsBySimboloAndDirecaoAndDetectadoEmAfter(anyString(), eq(Movimento.CAIU), any());
    }
}
