package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.MarcoAtingido;
import com.example.bc_monitor.enums.Movimento;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import static com.example.bc_monitor.client.TelegramClient.escaparHtml;

/**
 * Texto (HTML do Telegram) de um marco de preço. Lógica pura, sem Spring.
 * <pre>
 * 🎯 BTC passou de US$ 48.000 ▲
 * Agora: US$ 48.012,40 · 14/12 15:32 (Brasília)
 * </pre>
 */
public final class MensagemMarco {

    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(MensagemAlerta.BRASILIA);

    private MensagemMarco() { }

    public static String formatar(MarcoAtingido marco) {
        boolean subiu = marco.direcao() == Movimento.SUBIU;
        return "🎯 <b>" + escaparHtml(ticker(marco.simbolo())) + "</b> "
                + (subiu ? "passou de " : "voltou abaixo de ") + valor(marco.valor()) + (subiu ? " ▲" : " ▼") + "\n"
                + "Agora: " + MensagemAlerta.preco(marco.precoAtual())
                + " · <i>" + HORA.format(marco.detectadoEm()) + " (Brasília)</i>";
    }

    /** {@code US$ 48.000} para marco inteiro; {@code US$ 0,80} / {@code US$ 57,50} para os demais. */
    public static String valor(BigDecimal valor) {
        if (valor.stripTrailingZeros().scale() <= 0) {
            return "US$ " + new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.forLanguageTag("pt-BR")))
                    .format(valor);
        }
        return MensagemAlerta.preco(valor);
    }

    private static String ticker(String simbolo) {
        return simbolo.endsWith("USDT") ? simbolo.substring(0, simbolo.length() - 4) : simbolo;
    }
}
