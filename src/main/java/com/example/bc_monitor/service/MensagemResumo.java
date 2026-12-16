package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.ResumoMoeda;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

import static com.example.bc_monitor.client.TelegramClient.escaparHtml;

/**
 * Textos do resumo diário: o prompt enviado à IA e a mensagem do Telegram.
 * Lógica pura, sem Spring. Os números vão na imagem (ou no texto, se a imagem falhar);
 * a IA só escreve o parágrafo de análise.
 */
public final class MensagemResumo {

    /** Texto da IA maior que isso é cortado na última frase completa. */
    static final int LIMITE_ANALISE = 1800;
    // a análise normal (~100 palavras) cabe com o resto na legenda da imagem (1024)
    private static final int MAXIMO_ALERTAS_LISTADOS = 10;

    private static final DateTimeFormatter DATA = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm").withZone(MensagemAlerta.BRASILIA);
    private static final BigDecimal MILHAO = BigDecimal.valueOf(1_000_000);
    private static final BigDecimal BILHAO = BigDecimal.valueOf(1_000_000_000);

    static final String SISTEMA = """
            Você é um analista que escreve o resumo diário de um bot de Telegram sobre criptomoedas.
            Escreva em português do Brasil, em um parágrafo curto, com no máximo 100 palavras.
            Regras obrigatórias:
            - Use somente os dados do JSON recebido. Não invente números, notícias, eventos, causas ou indicadores.
            - Não faça previsões e não recomende comprar, vender ou manter.
            - Diga qual moeda se destacou na alta e na queda, comente a amplitude (volatilidade) e,
              se houver, os alertas de movimentação do dia.
            - Os percentuais já estão calculados: cite-os como vierem, com vírgula decimal.
            - Texto corrido, sem títulos, sem listas, sem markdown e sem emojis.""";

    private MensagemResumo() { }

    /** Dados do dia em JSON para a IA. Montado à mão: só números e símbolos conhecidos. */
    public static String dadosParaIa(LocalDate dia, List<ResumoMoeda> moedas, List<Alerta> alertas) {
        String listaMoedas = moedas.stream().map(m -> """
                {"moeda":"%s","abertura":%s,"fechamento":%s,"maxima":%s,"minima":%s,\
                "variacao_dia_pct":"%s","amplitude_pct":"%s","volume_usdt":"%s"}"""
                .formatted(m.ticker(), m.abertura().toPlainString(), m.fechamento().toPlainString(),
                        m.maxima().toPlainString(), m.minima().toPlainString(),
                        percentualComSinal(m.variacaoPercentual()), percentual(m.amplitudePercentual()),
                        volume(m.volumeQuote())))
                .collect(Collectors.joining(",", "[", "]"));

        String listaAlertas = alertas.stream().map(a -> """
                {"moeda":"%s","direcao":"%s","variacao_pct":"%s","janela_min":%d,"acumulado":%b,"hora_brasilia":"%s"}"""
                .formatted(ticker(a.getSimbolo()), a.getDirecao() == Movimento.SUBIU ? "alta" : "queda",
                        percentualComSinal(a.getVariacaoPercentual()), a.getJanelaMinutos(), a.isAcumulado(),
                        HORA.format(a.getDetectadoEm())))
                .collect(Collectors.joining(",", "[", "]"));

        return """
                {"data":"%s","periodo":"das 21h do dia anterior às 21h (Brasília)","moedas":%s,"alertas":%s}"""
                .formatted(DATA.format(dia), listaMoedas, listaAlertas);
    }

    /**
     * Mensagem do Telegram (HTML) que acompanha a imagem.
     *
     * @param analise      texto da IA, ou {@code null} se nenhum provedor respondeu
     * @param incluirNumeros true quando a imagem falhou: os números vão no texto
     */
    public static String mensagem(LocalDate dia, List<ResumoMoeda> moedas, List<Alerta> alertas,
                                  String analise, boolean incluirNumeros) {
        StringBuilder texto = new StringBuilder();
        texto.append("📊 <b>Resumo do dia ").append(DATA.format(dia)).append("</b>\n\n");

        if (incluirNumeros) {
            for (ResumoMoeda m : moedas) {
                texto.append(linhaMoeda(m)).append('\n');
            }
            texto.append('\n');
        }

        String limpa = limparAnalise(analise);
        if (limpa == null) {
            texto.append("<i>Análise automática indisponível hoje.</i>\n");
        } else {
            texto.append(escaparHtml(limpa)).append('\n');
        }

        if (!alertas.isEmpty()) {
            texto.append("\n<b>Alertas do dia</b>\n");
            alertas.stream().limit(MAXIMO_ALERTAS_LISTADOS).forEach(a -> texto
                    .append(a.getDirecao() == Movimento.SUBIU ? "📈 " : "📉 ")
                    .append(escaparHtml(ticker(a.getSimbolo()))).append(' ')
                    .append(percentualComSinal(a.getVariacaoPercentual()))
                    .append(quando(a)).append(", às ")
                    .append(HORA.format(a.getDetectadoEm())).append('\n'));
            if (alertas.size() > MAXIMO_ALERTAS_LISTADOS) {
                texto.append("e mais ").append(alertas.size() - MAXIMO_ALERTAS_LISTADOS).append(" alertas\n");
            }
        }

        texto.append("\n<i>")
                .append(limpa == null ? "Resumo automático" : "Resumo automático gerado por IA")
                .append(" a partir de dados da Binance. Não é recomendação de investimento.</i>");
        return texto.toString();
    }

    /** {@code 🟢 <b>BTC</b> US$ 93.120,55  +1,77%  (amplitude 3,20%)}: a moeda numa linha, para o envio só em texto. */
    static String linhaMoeda(ResumoMoeda m) {
        return (m.variacaoPercentual().signum() >= 0 ? "🟢 " : "🔴 ")
                + "<b>" + escaparHtml(m.ticker()) + "</b> "
                + MensagemAlerta.preco(m.fechamento()) + "  "
                + percentualComSinal(m.variacaoPercentual())
                + "  (amplitude " + percentual(m.amplitudePercentual()) + ")";
    }

    public static String legendaImagem(LocalDate dia) {
        return "📊 Mercado cripto em " + DATA.format(dia);
    }

    /**
     * Tira markdown que o modelo insista em usar e corta texto longo demais na última frase.
     * Vazio vira {@code null} (= sem análise).
     */
    /** Tira títulos ({@code #}) e negrito ({@code ** __}) que o modelo insiste em usar mesmo instruído a não usar. */
    static String semMarkdown(String texto) {
        return texto
                .replaceAll("(?m)^#+\\s*", "")
                .replace("**", "")
                .replace("__", "");
    }

    static String limparAnalise(String analise) {
        if (analise == null) {
            return null;
        }
        String limpa = semMarkdown(analise)
                .replaceAll("\\n{3,}", "\n\n")
                .strip();
        if (limpa.isEmpty()) {
            return null;
        }
        if (limpa.length() > LIMITE_ANALISE) {
            String cortada = limpa.substring(0, LIMITE_ANALISE);
            int fimFrase = cortada.lastIndexOf(". ");
            limpa = fimFrase > 0 ? cortada.substring(0, fimFrase + 1) : cortada + "…";
        }
        return limpa;
    }

    /** {@code +3,12%} / {@code −3,12%}. */
    public static String percentualComSinal(BigDecimal valor) {
        String sinal = valor.signum() > 0 ? "+" : valor.signum() < 0 ? "−" : "";
        return sinal + percentual(valor.abs());
    }

    public static String percentual(BigDecimal valor) {
        return MensagemAlerta.percentual(valor);
    }

    /** {@code US$ 1,23 bi} / {@code US$ 845,1 mi}. */
    public static String volume(BigDecimal valor) {
        if (valor.compareTo(BILHAO) >= 0) {
            return "US$ " + decimal(valor.divide(BILHAO, 2, RoundingMode.HALF_UP)) + " bi";
        }
        if (valor.compareTo(MILHAO) >= 0) {
            return "US$ " + decimal(valor.divide(MILHAO, 1, RoundingMode.HALF_UP)) + " mi";
        }
        return MensagemAlerta.preco(valor);
    }

    private static String decimal(BigDecimal valor) {
        return valor.toPlainString().replace('.', ',');
    }

    private static String ticker(String simbolo) {
        return simbolo.endsWith("USDT") ? simbolo.substring(0, simbolo.length() - 4) : simbolo;
    }

    /** {@code " em 1 h"} para alerta de janela; {@code " no acumulado"} para o "segue caindo/subindo". */
    static String quando(Alerta alerta) {
        return alerta.isAcumulado() ? " no acumulado" : " em " + MensagemAlerta.janela(alerta.getJanelaMinutos());
    }
}
