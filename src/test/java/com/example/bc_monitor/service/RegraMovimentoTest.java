package com.example.bc_monitor.service;

import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.service.RegraMovimento.Avaliacao;
import com.example.bc_monitor.service.RegraMovimento.Decisao;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RegraMovimentoTest {

    private static final BigDecimal LIMIAR = new BigDecimal("2.5");

    private static BigDecimal bd(String valor) {
        return new BigDecimal(valor);
    }

    @Nested
    class Avaliar {

        @Test
        void janelaVaziaNaoGeraAvaliacao() {
            assertThat(RegraMovimento.avaliar(List.of(), bd("100"), LIMIAR)).isEmpty();
        }

        @Test
        void subidaExatamenteNoLimiarEhSubiu() {
            Optional<Avaliacao> avaliacao = RegraMovimento.avaliar(List.of(bd("100"), bd("101")), bd("102.5"), LIMIAR);

            assertThat(avaliacao).contains(new Avaliacao(Movimento.SUBIU, bd("100"), bd("2.5000")));
        }

        @Test
        void subidaLogoAbaixoDoLimiarNaoAlerta() {
            assertThat(RegraMovimento.avaliar(List.of(bd("100")), bd("102.49"), LIMIAR)).isEmpty();
        }

        @Test
        void quedaExatamenteNoLimiarEhCaiuContraAMaxima() {
            Optional<Avaliacao> avaliacao = RegraMovimento.avaliar(List.of(bd("99"), bd("100")), bd("97.5"), LIMIAR);

            assertThat(avaliacao).contains(new Avaliacao(Movimento.CAIU, bd("100"), bd("-2.5000")));
        }

        @Test
        void quedaLogoAbaixoDoLimiarNaoAlerta() {
            assertThat(RegraMovimento.avaliar(List.of(bd("100")), bd("97.51"), LIMIAR)).isEmpty();
        }

        @Test
        void comparaComAMinimaENaoComAPrimeiraLeitura() {
            // começou em 100, afundou para 95 e voltou a 98: subiu 3,16% desde a mínima
            Optional<Avaliacao> avaliacao = RegraMovimento.avaliar(List.of(bd("100"), bd("95")), bd("98"), LIMIAR);

            assertThat(avaliacao).map(Avaliacao::direcao).contains(Movimento.SUBIU);
            assertThat(avaliacao).map(Avaliacao::precoReferencia).contains(bd("95"));
        }

        @Test
        void quandoSubidaEQuedaPassamDoLimiarVenceAMaior() {
            // mínima 100, máxima 110, atual 104: +4% contra a mínima, -5,45% contra a máxima
            Optional<Avaliacao> avaliacao = RegraMovimento.avaliar(List.of(bd("100"), bd("110")), bd("104"), LIMIAR);

            assertThat(avaliacao).contains(new Avaliacao(Movimento.CAIU, bd("110"), bd("-5.4545")));
        }
    }

    @Nested
    class Decidir {

        private static final Instant AGORA = Instant.parse("2026-12-07T18:00:00Z");
        private static final Duration COOLDOWN = Duration.ofHours(4);
        private static final BigDecimal MULTIPLICADOR = new BigDecimal("2");

        /** Alerta de queda das 15h: máxima 100 antes da queda, −2% (100 → 98). */
        private Optional<Alerta> quedaDas15h(String variacao, Duration haQuantoTempo) {
            return Optional.of(new Alerta("BTCUSDT", Movimento.CAIU, bd("100"), bd("98"), bd(variacao), 60,
                    AGORA.minus(haQuantoTempo)));
        }

        private Avaliacao queda(String referencia, String variacao) {
            return new Avaliacao(Movimento.CAIU, bd(referencia), bd(variacao));
        }

        @Test
        void semAlertaAnteriorEhAlertaNovo() {
            Optional<Decisao> decisao = RegraMovimento.decidir(Optional.empty(), queda("100", "-2.0"), bd("98"),
                    AGORA, COOLDOWN, MULTIPLICADOR);

            assertThat(decisao).contains(new Decisao(Movimento.CAIU, bd("100"), bd("-2.0"), false));
        }

        @Test
        void novaPernaDe2PorCentoDentroDoCooldownNaoAlerta() {
            // às 15h caiu 2% (100 → 98); voltou a 100 e às 18h caiu 2% de novo (100 → 98): nada
            assertThat(RegraMovimento.decidir(quedaDas15h("-2.0", Duration.ofHours(3)), queda("100", "-2.0"),
                    bd("98"), AGORA, COOLDOWN, MULTIPLICADOR)).isEmpty();
        }

        @Test
        void quedaAcumuladaDobradaDentroDoCooldownAlertaComoAcumulado() {
            // às 15h caiu 2% (100 → 98); às 18h mais 2% (98 → 96): 4% desde a máxima antes da queda
            Optional<Decisao> decisao = RegraMovimento.decidir(quedaDas15h("-2.0", Duration.ofHours(3)),
                    queda("98", "-2.0408"), bd("96"), AGORA, COOLDOWN, MULTIPLICADOR);

            assertThat(decisao).contains(new Decisao(Movimento.CAIU, bd("100"), bd("-4.0000"), true));
        }

        @Test
        void acumuladoLogoAbaixoDoDobroNaoAlerta() {
            assertThat(RegraMovimento.decidir(quedaDas15h("-2.0", Duration.ofHours(3)), queda("98", "-2.0"),
                    bd("96.01"), AGORA, COOLDOWN, MULTIPLICADOR)).isEmpty();
        }

        @Test
        void cadeiaSegueContraOMesmoTopo() {
            // o alerta acumulado de 4% guardou a referência 100; o próximo precisa de 8% contra 100
            Optional<Alerta> acumulado = Optional.of(new Alerta("BTCUSDT", Movimento.CAIU, bd("100"), bd("96"),
                    bd("-4.0"), 60, AGORA.minus(Duration.ofHours(1))));

            assertThat(RegraMovimento.decidir(acumulado, queda("96", "-2.1"), bd("94"), AGORA, COOLDOWN, MULTIPLICADOR))
                    .isEmpty();
            assertThat(RegraMovimento.decidir(acumulado, queda("94", "-2.2"), bd("92"), AGORA, COOLDOWN, MULTIPLICADOR))
                    .contains(new Decisao(Movimento.CAIU, bd("100"), bd("-8.0000"), true));
        }

        @Test
        void quedaGrandeNaJanelaDentroDoCooldownAlertaComoNova() {
            // subiu acima do topo antigo e desabou: −5% na janela passa do dobro de 2%, mesmo com acumulado pequeno
            Optional<Decisao> decisao = RegraMovimento.decidir(quedaDas15h("-2.0", Duration.ofHours(3)),
                    queda("104", "-5.0"), bd("98.8"), AGORA, COOLDOWN, MULTIPLICADOR);

            assertThat(decisao).contains(new Decisao(Movimento.CAIU, bd("104"), bd("-5.0"), false));
        }

        @Test
        void quandoJanelaEAcumuladoDobramVenceOAcumuladoComOTopoOriginal() {
            // às 15h −2% contra 100; agora um tombo de 98,5 para 94,5 (−4,06% na janela, −5,5% desde 100)
            Optional<Decisao> decisao = RegraMovimento.decidir(quedaDas15h("-2.0", Duration.ofHours(3)),
                    queda("98.5", "-4.0609"), bd("94.5"), AGORA, COOLDOWN, MULTIPLICADOR);

            assertThat(decisao).contains(new Decisao(Movimento.CAIU, bd("100"), bd("-5.5000"), true));
        }

        @Test
        void cooldownVencidoExatamenteEhAlertaNovo() {
            assertThat(RegraMovimento.decidir(quedaDas15h("-2.0", COOLDOWN), queda("100", "-2.0"), bd("98"),
                    AGORA, COOLDOWN, MULTIPLICADOR))
                    .contains(new Decisao(Movimento.CAIU, bd("100"), bd("-2.0"), false));
        }

        @Test
        void subidaAcumuladaUsaAMinimaAntesDaAlta() {
            Optional<Alerta> alta = Optional.of(new Alerta("XRPUSDT", Movimento.SUBIU, bd("2.00"), bd("2.08"),
                    bd("4.0"), 60, AGORA.minus(Duration.ofHours(2))));
            Avaliacao novaAlta = new Avaliacao(Movimento.SUBIU, bd("2.10"), bd("4.7619"));

            assertThat(RegraMovimento.decidir(alta, novaAlta, bd("2.20"), AGORA, Duration.ofHours(6), MULTIPLICADOR))
                    .contains(new Decisao(Movimento.SUBIU, bd("2.00"), bd("10.0000"), true));
        }

        @Test
        void recusaAlertaAnteriorDeOutraDirecao() {
            // o cooldown é por direção: misturar as duas é erro de quem chama
            assertThatThrownBy(() -> RegraMovimento.decidir(quedaDas15h("-2.0", Duration.ofMinutes(10)),
                    new Avaliacao(Movimento.SUBIU, bd("98"), bd("2.5")), bd("100.45"), AGORA, COOLDOWN, MULTIPLICADOR))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class PassaManada {

        private static final BigDecimal MULTIPLICADOR = new BigDecimal("1.5");

        @Test
        void semAlertaDoLiderPassa() {
            assertThat(RegraMovimento.passaManada(bd("-2.5"), bd("2.5"), false, MULTIPLICADOR)).isTrue();
        }

        @Test
        void comAlertaDoLiderPrecisaDeUmaVezEMeia() {
            assertThat(RegraMovimento.passaManada(bd("-3.74"), bd("2.5"), true, MULTIPLICADOR)).isFalse();
            assertThat(RegraMovimento.passaManada(bd("-3.75"), bd("2.5"), true, MULTIPLICADOR)).isTrue();
        }
    }
}
