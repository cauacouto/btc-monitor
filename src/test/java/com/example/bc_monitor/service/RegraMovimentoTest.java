package com.example.bc_monitor.service;

import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.service.RegraMovimento.Avaliacao;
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
    class DeveAlertar {

        private static final Instant AGORA = Instant.parse("2026-12-07T12:00:00Z");
        private static final Duration COOLDOWN = Duration.ofMinutes(60);
        private static final BigDecimal MULTIPLICADOR = new BigDecimal("2");

        private Optional<Alerta> ultimo(Movimento direcao, String variacao, Duration haQuantoTempo) {
            return Optional.of(new Alerta("BTCUSDT", direcao, bd("100"), bd("97"), bd(variacao), 60,
                    AGORA.minus(haQuantoTempo)));
        }

        private Avaliacao nova(Movimento direcao, String variacao) {
            return new Avaliacao(direcao, bd("100"), bd(variacao));
        }

        @Test
        void semAlertaAnteriorAlerta() {
            assertThat(RegraMovimento.deveAlertar(Optional.empty(), nova(Movimento.CAIU, "-2.5"),
                    AGORA, COOLDOWN, MULTIPLICADOR)).isTrue();
        }

        @Test
        void dentroDoCooldownMesmaDirecaoSemReforcoNaoAlerta() {
            assertThat(RegraMovimento.deveAlertar(ultimo(Movimento.CAIU, "-2.6", Duration.ofMinutes(10)),
                    nova(Movimento.CAIU, "-4.0"), AGORA, COOLDOWN, MULTIPLICADOR)).isFalse();
        }

        @Test
        void dentroDoCooldownComReforcoDobradoAlerta() {
            assertThat(RegraMovimento.deveAlertar(ultimo(Movimento.CAIU, "-2.6", Duration.ofMinutes(10)),
                    nova(Movimento.CAIU, "-5.2"), AGORA, COOLDOWN, MULTIPLICADOR)).isTrue();
        }

        @Test
        void recusaAlertaAnteriorDeOutraDirecao() {
            // o cooldown é por direção: misturar as duas é erro de quem chama
            assertThatThrownBy(() -> RegraMovimento.deveAlertar(ultimo(Movimento.CAIU, "-2.6", Duration.ofMinutes(10)),
                    nova(Movimento.SUBIU, "2.5"), AGORA, COOLDOWN, MULTIPLICADOR))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void cooldownVencidoExatamenteAlertaDeNovo() {
            assertThat(RegraMovimento.deveAlertar(ultimo(Movimento.CAIU, "-2.6", COOLDOWN),
                    nova(Movimento.CAIU, "-2.5"), AGORA, COOLDOWN, MULTIPLICADOR)).isTrue();
        }
    }
}
