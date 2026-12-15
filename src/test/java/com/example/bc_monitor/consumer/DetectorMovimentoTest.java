package com.example.bc_monitor.consumer;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.example.bc_monitor.service.Metricas;
import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.config.AlertaProperties;
import com.example.bc_monitor.config.AlertaProperties.Manada;
import com.example.bc_monitor.config.AlertaProperties.RegraMoeda;
import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.MovimentoRelevante;
import com.example.bc_monitor.dto.PrecoColetado;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.producer.AlertaProducer;
import com.example.bc_monitor.repository.AlertaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.client.ResourceAccessException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DetectorMovimentoTest {

    private static final Instant AGORA = Instant.parse("2026-12-07T15:00:00Z");
    private static final String BTC = "BTCUSDT";
    private static final String ETH = "ETHUSDT";
    private static final String XRP = "XRPUSDT";

    // janelas de 60 e 240 min, reforço 2x, atraso máximo 120 s; manada: BTC lidera, 60 min, 1,5x
    private final AlertaProperties props = new AlertaProperties(60, 240, new BigDecimal("2"), 120,
            Map.of(BTC, new RegraMoeda(new BigDecimal("2.5"), new BigDecimal("5"), 240),
                    ETH, new RegraMoeda(new BigDecimal("2.5"), new BigDecimal("6"), 240),
                    XRP, new RegraMoeda(new BigDecimal("4"), new BigDecimal("10"), 360)),
            new Manada(BTC, 60, new BigDecimal("1.5")));
    private final AlertaRepository repositorio = mock(AlertaRepository.class);
    private final AlertaProducer producer = mock(AlertaProducer.class);
    private final BinanceClient binance = mock(BinanceClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final DetectorMovimento detector = new DetectorMovimento(props, repositorio, producer, binance,
            Clock.fixed(AGORA, ZoneOffset.UTC), List.of(BTC, ETH, XRP), new Metricas(registry));

    @BeforeEach
    void preparar() {
        when(repositorio.save(any(Alerta.class))).thenAnswer(chamada -> chamada.getArgument(0));
        when(repositorio.findTopBySimboloAndDirecaoOrderByDetectadoEmDesc(anyString(), any())).thenReturn(Optional.empty());
    }

    private static PrecoColetado leitura(String preco, Instant quando) {
        return leitura(BTC, preco, quando);
    }

    private static PrecoColetado leitura(String simbolo, String preco, Instant quando) {
        return new PrecoColetado(simbolo, new BigDecimal(preco), BigDecimal.ZERO, quando, null);
    }

    private MovimentoRelevante publicado() {
        ArgumentCaptor<MovimentoRelevante> captor = ArgumentCaptor.forClass(MovimentoRelevante.class);
        verify(producer).publicar(captor.capture());
        return captor.getValue();
    }

    @Test
    void altaAcimaDoLimiarContraAMinimaDaJanelaGeraAlerta() {
        detector.analisar(leitura("100", AGORA.minus(Duration.ofSeconds(90))));
        detector.analisar(leitura("103", AGORA));

        MovimentoRelevante alerta = publicado();
        assertThat(alerta.direcao()).isEqualTo(Movimento.SUBIU);
        assertThat(alerta.precoReferencia()).isEqualByComparingTo("100");
        assertThat(alerta.variacaoPercentual()).isEqualByComparingTo("3.0000");
        verify(repositorio).save(any(Alerta.class));
        assertThat(registry.counter("btc.alertas", "simbolo", BTC, "direcao", "SUBIU").count()).isEqualTo(1);
    }

    @Test
    void variacaoAbaixoDoLimiarNaoAlerta() {
        detector.analisar(leitura("100", AGORA.minus(Duration.ofSeconds(60))));
        detector.analisar(leitura("102.4", AGORA));

        verify(producer, never()).publicar(any());
    }

    @Test
    void leituraForaDeOrdemEIgnorada() {
        detector.analisar(leitura("100", AGORA));
        detector.analisar(leitura("50", AGORA.minusSeconds(30)));   // mais velha que a última: ignorada
        detector.analisar(leitura("100.5", AGORA.plusSeconds(1)));

        verify(producer, never()).publicar(any());
    }

    @Test
    void leituraAtrasadaAlimentaAJanelaMasNaoAlerta() {
        detector.analisar(leitura("100", AGORA.minus(Duration.ofMinutes(10))));
        detector.analisar(leitura("110", AGORA.minus(Duration.ofMinutes(5))));  // +10%, mas velha demais

        verify(producer, never()).publicar(any());

        // a leitura atrasada entrou na janela: 104 é −5,45% contra a máxima 110 (maior que +4% contra 100)
        detector.analisar(leitura("104", AGORA));
        MovimentoRelevante alerta = publicado();
        assertThat(alerta.direcao()).isEqualTo(Movimento.CAIU);
        assertThat(alerta.precoReferencia()).isEqualByComparingTo("110");
    }

    @Test
    void leituraMaisVelhaQueAJanelaCurtaSoContaNaDeQuatroHoras() {
        detector.analisar(leitura("100", AGORA.minus(Duration.ofMinutes(61))));  // fora da janela de 60 min
        detector.analisar(leitura("103", AGORA));                                // +3%: abaixo dos 5% de 4 h

        verify(producer, never()).publicar(any());
    }

    @Test
    void subidaLentaQueACurtaNaoPegaSaiNaJanelaDeQuatroHoras() {
        detector.analisar(leitura("100", AGORA.minus(Duration.ofHours(3))));     // atrasada: só alimenta
        detector.analisar(leitura("104", AGORA.minus(Duration.ofMinutes(30))));  // atrasada: só alimenta
        detector.analisar(leitura("105.2", AGORA));  // +1,15% em 1 h, +5,2% em 4 h

        MovimentoRelevante alerta = publicado();
        assertThat(alerta.janelaMinutos()).isEqualTo(240);
        assertThat(alerta.precoReferencia()).isEqualByComparingTo("100");
        assertThat(alerta.acumulado()).isFalse();
    }

    @Test
    void leituraMaisVelhaQueQuatroHorasSaiDeTudo() {
        detector.analisar(leitura("100", AGORA.minus(Duration.ofMinutes(241))));
        detector.analisar(leitura("106", AGORA));

        verify(producer, never()).publicar(any());
    }

    @Test
    void limiarEhPorMoeda() {
        // XRP precisa de 4%: 3,9% não alerta, o que no BTC (2,5%) alertaria
        detector.analisar(leitura(XRP, "2.00", AGORA.minusSeconds(60)));
        detector.analisar(leitura(XRP, "2.078", AGORA.minusSeconds(30)));
        verify(producer, never()).publicar(any());

        detector.analisar(leitura(XRP, "2.08", AGORA));
        assertThat(publicado().simbolo()).isEqualTo(XRP);
    }

    @Test
    void cooldownDoXrpEhDeSeisHoras() {
        Alerta anterior = new Alerta(XRP, Movimento.SUBIU, new BigDecimal("2.00"), new BigDecimal("2.08"),
                new BigDecimal("4.0"), 60, AGORA.minus(Duration.ofHours(5)));
        when(repositorio.findTopBySimboloAndDirecaoOrderByDetectadoEmDesc(XRP, Movimento.SUBIU)).thenReturn(Optional.of(anterior));

        // voltou a 2,00 e subiu 4% de novo: 5 h depois ainda é a mesma "conversa"
        detector.analisar(leitura(XRP, "2.00", AGORA.minusSeconds(60)));
        detector.analisar(leitura(XRP, "2.08", AGORA));

        verify(producer, never()).publicar(any());
    }

    @Test
    void altcoinNaManadaDoBtcPrecisaDeUmaVezEMeiaOLimiar() {
        when(repositorio.existsBySimboloAndDirecaoAndDetectadoEmAfter(eq(BTC), eq(Movimento.CAIU), any())).thenReturn(true);

        detector.analisar(leitura(ETH, "100", AGORA.minusSeconds(90)));
        detector.analisar(leitura(ETH, "97", AGORA.minusSeconds(60)));    // −3%: passa 2,5%, não passa 3,75%
        verify(producer, never()).publicar(any());

        detector.analisar(leitura(ETH, "96.25", AGORA));                   // −3,75%
        assertThat(publicado().simbolo()).isEqualTo(ETH);
        verify(repositorio, atLeastOnce()).existsBySimboloAndDirecaoAndDetectadoEmAfter(BTC, Movimento.CAIU,
                AGORA.minus(Duration.ofMinutes(60)));
    }

    @Test
    void altcoinNaManadaDoBtcQueAindaNaoGravouOAlertaTambemPrecisaDeMais() {
        // mesma coleta, partições diferentes: o ETH chega antes de o alerta do BTC estar no banco,
        // mas o BTC já anda −1,7% na janela (mais que 2,5% ÷ 1,5 = 1,67%): é a manada
        detector.analisar(leitura("100", AGORA.minusSeconds(60)));
        detector.analisar(leitura("98.3", AGORA.minusSeconds(30)));
        detector.analisar(leitura(ETH, "100", AGORA.minusSeconds(60)));
        detector.analisar(leitura(ETH, "97", AGORA));

        verify(producer, never()).publicar(any());
    }

    @Test
    void btcParadoNaoSeguraAAltcoin() {
        detector.analisar(leitura("100", AGORA.minusSeconds(60)));
        detector.analisar(leitura("99", AGORA.minusSeconds(30)));      // −1%: menos que 2,5% ÷ 1,5
        detector.analisar(leitura(ETH, "100", AGORA.minusSeconds(60)));
        detector.analisar(leitura(ETH, "97", AGORA));

        assertThat(publicado().simbolo()).isEqualTo(ETH);
    }

    @Test
    void altcoinSemAlertaDoBtcUsaOProprioLimiar() {
        detector.analisar(leitura(ETH, "100", AGORA.minusSeconds(60)));
        detector.analisar(leitura(ETH, "97", AGORA));

        assertThat(publicado().simbolo()).isEqualTo(ETH);
    }

    @Test
    void oLiderNaoPassaPeloFiltroDaManada() {
        detector.analisar(leitura("100", AGORA.minusSeconds(60)));
        detector.analisar(leitura("97", AGORA));

        assertThat(publicado().simbolo()).isEqualTo(BTC);
        verify(repositorio, never()).existsBySimboloAndDirecaoAndDetectadoEmAfter(anyString(), any(), any());
    }

    @Test
    void moedaColetadaSemRegraDerrubaASubida() {
        assertThatThrownBy(() -> new DetectorMovimento(props, repositorio, producer, binance,
                Clock.fixed(AGORA, ZoneOffset.UTC), List.of(BTC, "DOGEUSDT"), new Metricas(registry)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DOGEUSDT");
    }

    @Test
    void dentroDoCooldownSoAlertaDeNovoSeAVariacaoDobrar() {
        Alerta anterior = new Alerta(BTC, Movimento.SUBIU, new BigDecimal("100"), new BigDecimal("102.8"),
                new BigDecimal("2.8"), 60, AGORA.minus(Duration.ofMinutes(20)));
        when(repositorio.findTopBySimboloAndDirecaoOrderByDetectadoEmDesc(BTC, Movimento.SUBIU)).thenReturn(Optional.of(anterior));

        detector.analisar(leitura("100", AGORA.minusSeconds(60)));
        detector.analisar(leitura("103", AGORA.minusSeconds(30)));   // +3%: menos que 2 x 2,8%
        verify(producer, never()).publicar(any());

        detector.analisar(leitura("106", AGORA));                    // +6%: passa de 5,6%
        assertThat(publicado().variacaoPercentual()).isEqualByComparingTo("6.0000");
    }

    @Test
    void novaPernaDentroDoCooldownSoSaiComoQuedaAcumulada() {
        // às 12h caiu 2,8% (100 → 97,2); agora mais uma perna de 2,9% leva o acumulado a 5,6% contra 100
        Alerta anterior = new Alerta(BTC, Movimento.CAIU, new BigDecimal("100"), new BigDecimal("97.2"),
                new BigDecimal("-2.8"), 60, AGORA.minus(Duration.ofMinutes(50)));
        when(repositorio.findTopBySimboloAndDirecaoOrderByDetectadoEmDesc(BTC, Movimento.CAIU)).thenReturn(Optional.of(anterior));

        detector.analisar(leitura("97.2", AGORA.minusSeconds(30)));
        detector.analisar(leitura("94.4", AGORA));

        MovimentoRelevante alerta = publicado();
        assertThat(alerta.acumulado()).isTrue();
        assertThat(alerta.precoReferencia()).isEqualByComparingTo("100");
        assertThat(alerta.variacaoPercentual()).isEqualByComparingTo("-5.6000");
        ArgumentCaptor<Alerta> salvo = ArgumentCaptor.forClass(Alerta.class);
        verify(repositorio).save(salvo.capture());
        assertThat(salvo.getValue().isAcumulado()).isTrue();
    }

    @Test
    void aquecimentoCarregaAJanelaSemOCandleAberto() {
        when(binance.buscarKlines(eq(BTC), eq("1m"), eq(240))).thenReturn(List.of(
                candle("100", AGORA.minus(Duration.ofMinutes(2))),
                candle("101", AGORA.minus(Duration.ofMinutes(1))),
                candle("50", AGORA.plusSeconds(30))));                // ainda aberto: fica de fora

        detector.aquecerJanelas();
        detector.analisar(leitura("103", AGORA));

        // comparado com a mínima aquecida (100), não com o candle aberto (50)
        assertThat(publicado().precoReferencia()).isEqualByComparingTo("100");
    }

    @Test
    void aquecimentoSemBinanceNaoDerrubaASubida() {
        when(binance.buscarKlines(anyString(), anyString(), anyInt())).thenThrow(new ResourceAccessException("451"));

        assertThatCode(detector::aquecerJanelas).doesNotThrowAnyException();
    }

    private static BinanceKline candle(String fechamento, Instant fechadoEm) {
        BigDecimal f = new BigDecimal(fechamento);
        return new BinanceKline(fechadoEm.minus(Duration.ofMinutes(1)), f, f, f, f, fechadoEm, BigDecimal.ONE);
    }
}
