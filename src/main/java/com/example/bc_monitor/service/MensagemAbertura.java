package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.AberturaMoeda;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;

import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

import static com.example.bc_monitor.client.TelegramClient.escaparHtml;

/**
 * Texto (HTML do Telegram) da abertura do dia, às 9h de Brasília. Lógica pura, sem Spring.
 * <pre>
 * ☀️ Bom dia! Como o mercado amanheceu — 14/12
 * variação desde ontem às 21h
 *
 * BTC US$ 47.701,18 ▲ +0,80%
 *
 * 🔔 Alertas da madrugada: nenhum
 * 🤖 frase da IA
 * </pre>
 */
public final class MensagemAbertura {

    static final int LIMITE_FRASE = 200;
    private static final int MAXIMO_ALERTAS_LISTADOS = 3;

    private static final DateTimeFormatter DIA_MES = DateTimeFormatter.ofPattern("dd/MM");
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm").withZone(MensagemAlerta.BRASILIA);

    static final String SISTEMA = """
            Você é um analista de mercado de criptomoedas que escreve em português do Brasil para um canal do Telegram.
            Recebe em JSON como as moedas passaram a noite, das 21h de ontem até agora (9h de Brasília),
            e os alertas de movimentação dessa madrugada.
            Responda com UMA frase de no máximo 200 caracteres sobre o clima do mercado durante a noite.
            - Use só os números do JSON; não invente preços, notícias ou causas.
            - Não faça recomendação de investimento.
            - Sem emojis, sem markdown, sem títulos, sem aspas.""";

    private MensagemAbertura() { }

    public static String dadosParaIa(LocalDate dia, List<AberturaMoeda> moedas, List<Alerta> alertas) {
        String listaMoedas = moedas.stream().map(m -> """
                {"moeda":"%s","preco_21h":"%s","preco_agora":"%s","variacao_pct":"%s"}"""
                .formatted(ticker(m.simbolo()), m.abertura().toPlainString(), m.atual().toPlainString(),
                        m.variacaoPercentual().setScale(2, RoundingMode.HALF_UP).toPlainString()))
                .collect(Collectors.joining(",", "[", "]"));
        String listaAlertas = alertas.stream().map(a -> """
                {"moeda":"%s","direcao":"%s","variacao_pct":"%s","acumulado":%b,"hora_brasilia":"%s"}"""
                .formatted(ticker(a.getSimbolo()), a.getDirecao(),
                        a.getVariacaoPercentual().setScale(2, RoundingMode.HALF_UP).toPlainString(),
                        a.isAcumulado(), HORA.format(a.getDetectadoEm())))
                .collect(Collectors.joining(",", "[", "]"));
        return """
                {"data":"%s","periodo":"desde as 21h de ontem até as 9h (Brasília)","moedas":%s,"alertas":%s}"""
                .formatted(dia, listaMoedas, listaAlertas);
    }

    public static String mensagem(LocalDate dia, List<AberturaMoeda> moedas, List<Alerta> alertas, String fraseIa) {
        StringBuilder texto = new StringBuilder()
                .append("☀️ <b>Bom dia! Como o mercado amanheceu</b> — ").append(DIA_MES.format(dia)).append('\n')
                .append("<i>variação desde ontem às 21h</i>\n\n");
        for (AberturaMoeda moeda : moedas) {
            texto.append("<b>").append(escaparHtml(ticker(moeda.simbolo()))).append("</b> ")
                    .append(MensagemAlerta.preco(moeda.atual())).append(' ')
                    .append(seta(moeda)).append(' ')
                    .append(MensagemResumo.percentualComSinal(moeda.variacaoPercentual())).append('\n');
        }
        texto.append('\n').append(linhasAlertas(alertas));
        String frase = limparFrase(fraseIa);
        if (frase != null) {
            texto.append("\n🤖 ").append(escaparHtml(frase));
        }
        return texto.toString();
    }

    /** Sem markdown, uma linha só, espaços colapsados, até {@value #LIMITE_FRASE} caracteres; vazia vira {@code null}. */
    public static String limparFrase(String frase) {
        if (frase == null) {
            return null;
        }
        String limpa = MensagemResumo.semMarkdown(frase).replaceAll("\\s+", " ").trim();
        if (limpa.isEmpty()) {
            return null;
        }
        if (limpa.length() > LIMITE_FRASE) {
            int corte = limpa.lastIndexOf(' ', LIMITE_FRASE - 1);
            limpa = (corte > 0 ? limpa.substring(0, corte) : limpa.substring(0, LIMITE_FRASE - 1)) + "…";
        }
        return limpa;
    }

    private static String linhasAlertas(List<Alerta> alertas) {
        if (alertas.isEmpty()) {
            return "🔔 Alertas da madrugada: nenhum";
        }
        StringBuilder linhas = new StringBuilder("🔔 Alertas da madrugada: ").append(alertas.size());
        alertas.stream().limit(MAXIMO_ALERTAS_LISTADOS).forEach(a -> linhas.append("\n• ")
                .append(escaparHtml(ticker(a.getSimbolo()))).append(' ')
                .append(a.getDirecao() == Movimento.SUBIU ? "subiu" : "caiu").append(' ')
                .append(MensagemResumo.percentual(a.getVariacaoPercentual().abs()))
                .append(a.isAcumulado() ? " no acumulado" : "")
                .append(" às ").append(HORA.format(a.getDetectadoEm())));
        if (alertas.size() > MAXIMO_ALERTAS_LISTADOS) {
            linhas.append("\n• e mais ").append(alertas.size() - MAXIMO_ALERTAS_LISTADOS);
        }
        return linhas.toString();
    }

    private static String seta(AberturaMoeda moeda) {
        int sinal = moeda.variacaoPercentual().signum();
        return sinal > 0 ? "▲" : sinal < 0 ? "▼" : "=";
    }

    private static String ticker(String simbolo) {
        return simbolo.endsWith("USDT") ? simbolo.substring(0, simbolo.length() - 4) : simbolo;
    }
}
