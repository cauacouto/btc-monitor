package com.example.bc_monitor.service;

import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MensagemResumoTest {

    @Test
    void alertaDeJanelaEmHorasEAcumuladoSemJanela() {
        Instant quando = Instant.parse("2026-12-07T21:00:00Z");
        Movimento caiu = Movimento.CAIU;
        Alerta deJanela = new Alerta("BTCUSDT", caiu,
                new BigDecimal("100"), new BigDecimal("98"), new BigDecimal("-2"), 240, quando);
        Alerta acumulado = new Alerta("BTCUSDT", caiu,
                new BigDecimal("100"), new BigDecimal("96"), new BigDecimal("-4"), 60, quando, true);

        assertThat(MensagemResumo.quando(deJanela)).isEqualTo(" em 4 h");
        assertThat(MensagemResumo.quando(acumulado)).isEqualTo(" no acumulado");
        assertThat(MensagemResumo.dadosParaIa(LocalDate.of(2026, 12, 7), List.of(), List.of(acumulado)))
                .contains("\"acumulado\":true");
    }

    @Test
    void percentualComSinal() {
        assertThat(MensagemResumo.percentualComSinal(new BigDecimal("3.1"))).isEqualTo("+3,10%");
        assertThat(MensagemResumo.percentualComSinal(new BigDecimal("-0.456"))).isEqualTo("−0,46%");
        assertThat(MensagemResumo.percentualComSinal(BigDecimal.ZERO)).isEqualTo("0,00%");
    }

    @Test
    void volumeEmBilhoesEMilhoes() {
        assertThat(MensagemResumo.volume(new BigDecimal("1850000000"))).isEqualTo("US$ 1,85 bi");
        assertThat(MensagemResumo.volume(new BigDecimal("95040000"))).isEqualTo("US$ 95,0 mi");
        assertThat(MensagemResumo.volume(new BigDecimal("1234.5"))).isEqualTo("US$ 1.234,50");
    }

    @Test
    void analiseDaIaPerdeMarkdownEEEscapada() {
        String texto = MensagemResumo.mensagem(LocalDate.of(2026, 12, 7), List.of(), List.of(),
                "## Resumo\n**BTC** subiu & ETH < 3%", false);

        assertThat(texto).contains("Resumo\nBTC subiu &amp; ETH &lt; 3%").doesNotContain("**", "##");
    }

    @Test
    void analiseVaziaContaComoSemIa() {
        assertThat(MensagemResumo.limparAnalise("   \n ")).isNull();
        assertThat(MensagemResumo.limparAnalise(null)).isNull();
    }

    @Test
    void analiseLongaECortadaNaUltimaFrase() {
        String frase = "O mercado andou de lado. ";
        String longa = frase.repeat(100);

        String cortada = MensagemResumo.limparAnalise(longa);

        assertThat(cortada.length()).isLessThanOrEqualTo(MensagemResumo.LIMITE_ANALISE);
        assertThat(cortada).endsWith("lado.");
    }
}
