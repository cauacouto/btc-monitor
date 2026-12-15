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
 * 📉 BTCUSDT caiu 3,12% em 1 h
 * Máx. da janela: US$ 91.500,00 → agora: US$ 88.645,20
 * 14:32 (Brasília)
 * </pre>
 */
public final class MensagemAlerta {

    public static final ZoneId BRASILIA = ZoneId.of("America/Sao_Paulo");

    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(BRASILIA);
    private static final BigDecimal CEM = BigDecimal.valueOf(100);

    private MensagemAlerta() { }

    public static String formatar(MovimentoRelevante alerta) {
        boolean subiu = alerta.direcao() == Movimento.SUBIU;
        String icone = subiu ? "📈" : "📉";
        String variacao = percentual(alerta.variacaoPercentual().abs());
        String titulo;
        String referencia;
        if (alerta.acumulado()) {
            titulo = (subiu ? "segue subindo: " : "segue caindo: ") + variacao + " no acumulado";
            referencia = subiu ? "Mín. antes da alta" : "Máx. antes da queda";
        } else {
            titulo = (subiu ? "subiu " : "caiu ") + variacao + " em " + janela(alerta.janelaMinutos());
            referencia = subiu ? "Mín. da janela" : "Máx. da janela";
        }

        return icone + " <b>" + escaparHtml(alerta.simbolo()) + "</b> " + titulo + "\n"
                + referencia + ": " + preco(alerta.precoReferencia()) + " → agora: " + preco(alerta.precoAtual()) + "\n"
                + "<i>" + HORA.format(alerta.detectadoEm()) + " (Brasília)</i>";
    }

    /** {@code 1 h}, {@code 4 h}; janela que não fecha em horas fica em minutos ({@code 45 min}). */
    static String janela(int minutos) {
        return minutos % 60 == 0 ? minutos / 60 + " h" : minutos + " min";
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
