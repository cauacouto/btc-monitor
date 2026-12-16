package com.example.bc_monitor.service;

import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.dto.AberturaMoeda;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MensagemAberturaTest {

    private static final LocalDate DIA = LocalDate.of(2026, 12, 14);

    private static final List<AberturaMoeda> MOEDAS = List.of(
            new AberturaMoeda("BTCUSDT", new BigDecimal("47321.62"), new BigDecimal("47701.18")),
            new AberturaMoeda("ETHUSDT", new BigDecimal("1458.13"), new BigDecimal("1452.30")));

    private static Alerta alerta(String simbolo, Movimento direcao, String variacao, Instant quando) {
        return new Alerta(simbolo, direcao, new BigDecimal("100"), new BigDecimal("102"), new BigDecimal(variacao), 60, quando);
    }

    @Test
    void variacaoDesdeAs21h() {
        AberturaMoeda moeda = new AberturaMoeda("BTCUSDT", new BigDecimal("100"), new BigDecimal("100.805"));

        assertThat(moeda.variacaoPercentual()).isEqualByComparingTo("0.8050");
    }

    @Test
    void mensagemSemAlertasNemIa() {
        String texto = MensagemAbertura.mensagem(DIA, MOEDAS, List.of(), null);

        assertThat(texto)
                .contains("☀️ <b>Bom dia! Como o mercado amanheceu</b> — 14/12")
                .contains("<i>variação desde ontem às 21h</i>")
                .contains("<b>BTC</b> US$ 47.701,18 ▲ +0,80%")
                .contains("<b>ETH</b> US$ 1.452,30 ▼ −0,40%")
                .contains("🔔 Alertas da madrugada: nenhum")
                .doesNotContain("🤖");
    }

    @Test
    void variacaoZeroUsaIgual() {
        String texto = MensagemAbertura.mensagem(DIA,
                List.of(new AberturaMoeda("BNBUSDT", new BigDecimal("441.10"), new BigDecimal("441.10"))), List.of(), null);

        assertThat(texto).contains("<b>BNB</b> US$ 441,10 = 0,00%");
    }

    @Test
    void listaNoMaximoTresAlertas() {
        List<Alerta> alertas = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            alertas.add(alerta("SOLUSDT", Movimento.CAIU, "-2.10", Instant.parse("2026-12-14T03:00:00Z").plusSeconds(600L * i)));
        }

        String texto = MensagemAbertura.mensagem(DIA, MOEDAS, alertas, null);

        assertThat(texto).contains("🔔 Alertas da madrugada: 7");
        assertThat(texto.lines().filter(l -> l.startsWith("• SOL")).count()).isEqualTo(3);
        assertThat(texto).contains("• e mais 4");
    }

    @Test
    void alertaMostraHoraDeBrasilia() {
        String texto = MensagemAbertura.mensagem(DIA, MOEDAS,
                List.of(alerta("BTCUSDT", Movimento.SUBIU, "2.15", Instant.parse("2026-12-14T06:12:00Z"))), null);

        assertThat(texto)
                .contains("🔔 Alertas da madrugada: 1")
                .contains("• BTC subiu 2,15% às 03:12");
    }

    @Test
    void alertaAcumuladoDizQueEhNoAcumulado() {
        Alerta acumulado = new Alerta("ETHUSDT", Movimento.CAIU, new BigDecimal("100"), new BigDecimal("96"),
                new BigDecimal("-4.0"), 60, Instant.parse("2026-12-14T06:12:00Z"), true);

        assertThat(MensagemAbertura.mensagem(DIA, MOEDAS, List.of(acumulado), null))
                .contains("• ETH caiu 4,00% no acumulado às 03:12");
        assertThat(MensagemAbertura.dadosParaIa(DIA, MOEDAS, List.of(acumulado))).contains("\"acumulado\":true");
    }

    @Test
    void fraseDaIaViraUmaLinhaCurtaEEscapada() {
        String frase = MensagemAbertura.limparFrase("Alta <forte>\n& rápida " + "x ".repeat(300));

        assertThat(frase).doesNotContain("\n").hasSizeLessThanOrEqualTo(200);
        String texto = MensagemAbertura.mensagem(DIA, MOEDAS, List.of(), frase);
        assertThat(texto).contains("🤖 Alta &lt;forte&gt; &amp; rápida");
        String linhaIa = texto.lines().filter(l -> l.startsWith("🤖")).findFirst().orElseThrow();
        assertThat(TelegramClient.tamanhoVisivel(linhaIa.substring(2).trim())).isLessThanOrEqualTo(200);
        assertThat(MensagemAbertura.limparFrase("   ")).isNull();
        assertThat(MensagemAbertura.limparFrase(null)).isNull();
    }

    @Test
    void fraseDaIaPerdeOMarkdown() {
        assertThat(MensagemAbertura.limparFrase("## Noite calma\n**BTC** firme e __ETH__ de lado."))
                .isEqualTo("Noite calma BTC firme e ETH de lado.");
    }

    @Test
    void dadosParaIaTrazemMoedasEAlertas() {
        String json = MensagemAbertura.dadosParaIa(DIA, MOEDAS,
                List.of(alerta("BTCUSDT", Movimento.SUBIU, "2.15", Instant.parse("2026-12-14T06:12:00Z"))));

        assertThat(json)
                .contains("\"moeda\":\"BTC\"")
                .contains("\"variacao_pct\":\"0.80\"")
                .contains("desde as 21h")
                .contains("\"hora_brasilia\":\"03:12\"");
    }
}
