package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.MovimentoRelevante;
import com.example.bc_monitor.enums.Movimento;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class MensagemAlertaTest {

    // 17:32 UTC = 14:32 em Brasília
    private static final Instant DETECTADO = Instant.parse("2026-12-07T17:32:00Z");

    @Test
    void formataQuedaContraMaximaDaJanela() {
        MovimentoRelevante alerta = new MovimentoRelevante(1L, "BTCUSDT", Movimento.CAIU,
                new BigDecimal("91500"), new BigDecimal("88645.2"), new BigDecimal("-3.1200"), 60, DETECTADO, false);

        assertThat(MensagemAlerta.formatar(alerta)).isEqualTo(
                "📉 <b>BTCUSDT</b> caiu 3,12% em 1 h\n"
                        + "Máx. da janela: US$ 91.500,00 → agora: US$ 88.645,20\n"
                        + "<i>07/12 14:32 (Brasília)</i>");
    }

    @Test
    void formataAltaContraMinimaDaJanela() {
        MovimentoRelevante alerta = new MovimentoRelevante(2L, "XRPUSDT", Movimento.SUBIU,
                new BigDecimal("2.1834"), new BigDecimal("2.25"), new BigDecimal("3.0503"), 60, DETECTADO, false);

        assertThat(MensagemAlerta.formatar(alerta))
                .startsWith("📈 <b>XRPUSDT</b> subiu 3,05% em 1 h\n")
                .contains("Mín. da janela: US$ 2,1834 → agora: US$ 2,25\n");
    }

    @Test
    void precoBaratoGanhaMaisCasas() {
        assertThat(MensagemAlerta.preco(new BigDecimal("0.00001234"))).isEqualTo("US$ 0,00001234");
        assertThat(MensagemAlerta.preco(new BigDecimal("144.6789"))).isEqualTo("US$ 144,68");
    }

    @Test
    void escapaSimboloComCaracteresDeHtml() {
        MovimentoRelevante alerta = new MovimentoRelevante(3L, "A<B&C", Movimento.SUBIU,
                BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("900"), 60, DETECTADO, false);

        assertThat(MensagemAlerta.formatar(alerta)).contains("<b>A&lt;B&amp;C</b>");
    }

    @Test
    void janelaDeQuatroHorasEmHorasEJanelaQuebradaEmMinutos() {
        MovimentoRelevante quatroHoras = new MovimentoRelevante(4L, "SOLUSDT", Movimento.SUBIU,
                new BigDecimal("100"), new BigDecimal("110"), new BigDecimal("10.0000"), 240, DETECTADO, false);
        MovimentoRelevante quebrada = new MovimentoRelevante(5L, "SOLUSDT", Movimento.SUBIU,
                new BigDecimal("100"), new BigDecimal("110"), new BigDecimal("10.0000"), 45, DETECTADO, false);

        assertThat(MensagemAlerta.formatar(quatroHoras)).startsWith("📈 <b>SOLUSDT</b> subiu 10,00% em 4 h\n");
        assertThat(MensagemAlerta.formatar(quebrada)).startsWith("📈 <b>SOLUSDT</b> subiu 10,00% em 45 min\n");
    }

    @Test
    void quedaAcumuladaDizQueSegueCaindoContraAMaximaAntesDaQueda() {
        MovimentoRelevante alerta = new MovimentoRelevante(6L, "BTCUSDT", Movimento.CAIU,
                new BigDecimal("100000"), new BigDecimal("96000"), new BigDecimal("-4.0000"), 60, DETECTADO, true);

        assertThat(MensagemAlerta.formatar(alerta)).isEqualTo(
                "📉 <b>BTCUSDT</b> segue caindo: 4,00% no acumulado\n"
                        + "Máx. antes da queda: US$ 100.000,00 → agora: US$ 96.000,00\n"
                        + "<i>07/12 14:32 (Brasília)</i>");
    }

    @Test
    void altaAcumuladaDizQueSegueSubindoContraAMinimaAntesDaAlta() {
        MovimentoRelevante alerta = new MovimentoRelevante(7L, "XRPUSDT", Movimento.SUBIU,
                new BigDecimal("2.00"), new BigDecimal("2.20"), new BigDecimal("10.0000"), 60, DETECTADO, true);

        assertThat(MensagemAlerta.formatar(alerta))
                .startsWith("📈 <b>XRPUSDT</b> segue subindo: 10,00% no acumulado\n")
                .contains("Mín. antes da alta: US$ 2,00 → agora: US$ 2,20\n");
    }
}
