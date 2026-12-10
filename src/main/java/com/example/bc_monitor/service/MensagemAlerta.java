package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.MovimentoRelevante;
import com.example.bc_monitor.enums.Movimento;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import static com.example.bc_monitor.client.TelegramClient.escaparHtml;

/**
 * Texto (HTML do Telegram) de um alerta. Lógica pura, sem Spring, para testar a formatação.
 * <pre>
 * <b>Alerta de queda</b> · #BTC
 * 🔴 −3,1% em 60 min
 * Preço: US$ 88.645,20
 * Máx. da janela: US$ 91.500,00
 * <i>07/12 14:32 (Brasília)</i>
 * </pre>
 */
public final class MensagemAlerta {

    public static final ZoneId BRASILIA = ZoneId.of("America/Sao_Paulo");

    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(BRASILIA);
    private static final BigDecimal CEM = BigDecimal.valueOf(100);
    private static final String SUFIXO_COTACAO = "USDT";

    private MensagemAlerta() { }

    public static String formatar(MovimentoRelevante alerta) {
        boolean subiu = alerta.direcao() == Movimento.SUBIU;
        String titulo = subiu ? "Alerta de alta" : "Alerta de queda";
        String icone = subiu ? "🟢" : "🔴";
        // menos tipográfico (U+2212), não o hífen
        String sinal = subiu ? "+" : "−";
        String referencia = subiu ? "Mín. da janela" : "Máx. da janela";

        return "<b>" + titulo + "</b> · #" + escaparHtml(hashtag(alerta.simbolo())) + "\n"
                + icone + " " + sinal + variacao(alerta.variacaoPercentual()) + " em " + alerta.janelaMinutos() + " min\n"
                + "Preço: " + preco(alerta.precoAtual()) + "\n"
                + referencia + ": " + preco(alerta.precoReferencia()) + "\n"
                + "<i>" + HORA.format(alerta.detectadoEm()) + " (Brasília)</i>";
    }

    /** {@code BTCUSDT} → {@code BTC}. Símbolo sem o sufixo (ou só o sufixo) fica inteiro. */
    private static String hashtag(String simbolo) {
        if (simbolo.endsWith(SUFIXO_COTACAO) && simbolo.length() > SUFIXO_COTACAO.length()) {
            return simbolo.substring(0, simbolo.length() - SUFIXO_COTACAO.length());
        }
        return simbolo;
    }

    /** {@code 3,1%}: valor absoluto, uma casa, arredondando o meio para cima. */
    private static String variacao(BigDecimal valor) {
        return formato("#,##0.0").format(valor.abs()) + "%";
    }

    /** {@code 3,12%}: duas casas, padrão brasileiro. */
    public static String percentual(BigDecimal valor) {
        return formato("#,##0.00").format(valor) + "%";
    }

    /**
     * {@code US$ 91.500,00}. Moeda barata ganha mais casas para a variação aparecer
     * (XRP a 2,1834 ou algo a 0,000012).
     */
    public static String preco(BigDecimal valor) {
        String padrao;
        if (valor.compareTo(CEM) >= 0) {
            padrao = "#,##0.00";
        } else if (valor.compareTo(BigDecimal.ONE) >= 0) {
            padrao = "#,##0.00##";
        } else {
            padrao = "#,##0.00######";
        }
        return "US$ " + formato(padrao).format(valor);
    }

    private static DecimalFormat formato(String padrao) {
        DecimalFormat formato = new DecimalFormat(padrao, DecimalFormatSymbols.getInstance(PT_BR));
        formato.setRoundingMode(RoundingMode.HALF_UP);
        return formato;
    }
}
