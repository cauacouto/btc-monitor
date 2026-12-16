package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.ResumoMoeda;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MensagemSemanalTest {

    private static final LocalDate PRIMEIRO = LocalDate.of(2026, 12, 13);
    private static final LocalDate ULTIMO = LocalDate.of(2026, 12, 19);

    /** Moeda com a variação da semana exata (abertura 100 → fechamento 100 + variação). */
    private static ResumoMoeda moeda(String simbolo, String variacao) {
        BigDecimal abertura = new BigDecimal("100");
        BigDecimal fechamento = abertura.add(new BigDecimal(variacao));
        return new ResumoMoeda(simbolo, abertura, abertura.max(fechamento).add(BigDecimal.ONE),
                abertura.min(fechamento).subtract(BigDecimal.ONE), fechamento, new BigDecimal("1500000000"), List.of());
    }

    private static final List<ResumoMoeda> MOEDAS = List.of(
            moeda("BTCUSDT", "1.20"), moeda("SOLUSDT", "8.40"), moeda("XRPUSDT", "-3.10"));

    @Test
    void melhorEPiorDaSemana() {
        String texto = MensagemSemanal.mensagem(PRIMEIRO, ULTIMO, MOEDAS, 12, 9, "Semana de alta.", false);

        assertThat(texto)
                .contains("🗓️ <b>Resumo da semana</b> — 13/12 a 19/12")
                .contains("🏆 Melhor: <b>SOL</b> +8,40%")
                .contains("📉 Pior: <b>XRP</b> −3,10%");
    }

    @Test
    void contagensNoPluralENoSingular() {
        assertThat(MensagemSemanal.mensagem(PRIMEIRO, ULTIMO, MOEDAS, 12, 9, null, false))
                .contains("🔔 12 alertas e 9 marcos de preço na semana");
        assertThat(MensagemSemanal.mensagem(PRIMEIRO, ULTIMO, MOEDAS, 1, 1, null, false))
                .contains("🔔 1 alerta e 1 marco de preço na semana");
    }

    @Test
    void semAnaliseAvisa() {
        String texto = MensagemSemanal.mensagem(PRIMEIRO, ULTIMO, MOEDAS, 0, 0, null, false);

        assertThat(texto)
                .contains("Análise automática indisponível nesta semana.")
                .contains("Resumo automático a partir de dados da Binance");
    }

    @Test
    void soTextoTrazOsNumeros() {
        assertThat(MensagemSemanal.mensagem(PRIMEIRO, ULTIMO, MOEDAS, 0, 0, "ok", true))
                .contains("<b>BTC</b> US$")
                .contains("(amplitude");
        assertThat(MensagemSemanal.mensagem(PRIMEIRO, ULTIMO, MOEDAS, 0, 0, "ok", false))
                .doesNotContain("(amplitude");
    }

    @Test
    void analiseSemMarkdownEEscapada() {
        String texto = MensagemSemanal.mensagem(PRIMEIRO, ULTIMO, MOEDAS, 0, 0, "**Alta** <forte>", false);

        assertThat(texto).contains("Alta &lt;forte&gt;").doesNotContain("**");
    }

    @Test
    void dadosParaIaTrazemASemana() {
        String json = MensagemSemanal.dadosParaIa(PRIMEIRO, ULTIMO, MOEDAS, 12, 9);

        assertThat(json)
                .contains("\"moeda\":\"SOL\"")
                .contains("\"variacao_semana_pct\":\"+8,40%\"")
                .contains("\"alertas\":12")
                .contains("\"marcos\":9");
    }

    @Test
    void legendaCurtaDaImagem() {
        assertThat(MensagemSemanal.legendaImagem(PRIMEIRO, ULTIMO)).isEqualTo("🗓️ <b>Resumo da semana</b> — 13/12 a 19/12");
    }
}
