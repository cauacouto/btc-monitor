package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.ResumoMoeda;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import static com.example.bc_monitor.client.TelegramClient.escaparHtml;
import static com.example.bc_monitor.service.MensagemResumo.percentual;
import static com.example.bc_monitor.service.MensagemResumo.percentualComSinal;
import static com.example.bc_monitor.service.MensagemResumo.volume;

/**
 * Texto (HTML do Telegram) do resumo da semana, publicado no domingo às 10h de Brasília.
 * Lógica pura, sem Spring; reaproveita os formatos do resumo diário.
 * <pre>
 * 🗓️ Resumo da semana — 13/12 a 19/12
 *
 * 🏆 Melhor: SOL +8,40%
 * 📉 Pior: XRP −3,10%
 * 🔔 12 alertas e 9 marcos de preço na semana
 *
 * análise da IA
 * </pre>
 */
public final class MensagemSemanal {

    private static final DateTimeFormatter DIA_MES = DateTimeFormatter.ofPattern("dd/MM");

    static final String SISTEMA = """
            Você é um analista que escreve o resumo semanal de um bot de Telegram sobre criptomoedas.
            Escreva em português do Brasil, em 2 ou 3 frases, com no máximo 80 palavras.
            Regras obrigatórias:
            - Use somente os dados do JSON recebido. Não invente números, notícias, eventos, causas ou indicadores.
            - Não faça previsões e não recomende comprar, vender ou manter.
            - Diga qual moeda se destacou na alta e na queda da semana, comente a amplitude (volatilidade) e,
              se houver, quantos alertas de movimentação e marcos de preço saíram.
            - Os percentuais já estão calculados: cite-os como vierem, com vírgula decimal.
            - Texto corrido, sem títulos, sem listas, sem markdown e sem emojis.""";

    private MensagemSemanal() { }

    /** Dados da semana em JSON para a IA. Montado à mão: só números e símbolos conhecidos. */
    public static String dadosParaIa(LocalDate primeiroDia, LocalDate ultimoDia, List<ResumoMoeda> moedas,
                                     int alertas, int marcos) {
        String listaMoedas = moedas.stream().map(m -> """
                {"moeda":"%s","abertura":%s,"fechamento":%s,"maxima":%s,"minima":%s,\
                "variacao_semana_pct":"%s","amplitude_pct":"%s","volume_usdt":"%s"}"""
                .formatted(m.ticker(), m.abertura().toPlainString(), m.fechamento().toPlainString(),
                        m.maxima().toPlainString(), m.minima().toPlainString(),
                        percentualComSinal(m.variacaoPercentual()), percentual(m.amplitudePercentual()),
                        volume(m.volumeQuote())))
                .collect(Collectors.joining(",", "[", "]"));
        return """
                {"de":"%s","ate":"%s","periodo":"de sábado 21h a sábado 21h (Brasília)","moedas":%s,\
                "alertas":%d,"marcos":%d}"""
                .formatted(DIA_MES.format(primeiroDia), DIA_MES.format(ultimoDia), listaMoedas, alertas, marcos);
    }

    public static String mensagem(LocalDate primeiroDia, LocalDate ultimoDia, List<ResumoMoeda> moedas,
                                  int alertas, int marcos, String analise, boolean incluirNumeros) {
        StringBuilder texto = new StringBuilder(legendaImagem(primeiroDia, ultimoDia)).append("\n\n");

        if (incluirNumeros) {
            for (ResumoMoeda m : moedas) {
                texto.append(MensagemResumo.linhaMoeda(m)).append('\n');
            }
            texto.append('\n');
        }

        if (!moedas.isEmpty()) {
            ResumoMoeda melhor = moedas.stream().max(Comparator.comparing(ResumoMoeda::variacaoPercentual)).orElseThrow();
            ResumoMoeda pior = moedas.stream().min(Comparator.comparing(ResumoMoeda::variacaoPercentual)).orElseThrow();
            texto.append("🏆 Melhor: <b>").append(escaparHtml(melhor.ticker())).append("</b> ")
                    .append(percentualComSinal(melhor.variacaoPercentual())).append('\n')
                    .append("📉 Pior: <b>").append(escaparHtml(pior.ticker())).append("</b> ")
                    .append(percentualComSinal(pior.variacaoPercentual())).append('\n');
        }
        texto.append("🔔 ").append(contagem(alertas, "alerta", "alertas"))
                .append(" e ").append(contagem(marcos, "marco de preço", "marcos de preço"))
                .append(" na semana\n\n");

        String limpa = MensagemResumo.limparAnalise(analise);
        if (limpa == null) {
            texto.append("<i>Análise automática indisponível nesta semana.</i>\n");
        } else {
            texto.append(escaparHtml(limpa)).append('\n');
        }

        texto.append("\n<i>")
                .append(limpa == null ? "Resumo automático" : "Resumo automático gerado por IA")
                .append(" a partir de dados da Binance. Não é recomendação de investimento.</i>");
        return texto.toString();
    }

    /** {@code 🗓️ <b>Resumo da semana</b> — 13/12 a 19/12}. */
    public static String legendaImagem(LocalDate primeiroDia, LocalDate ultimoDia) {
        return "🗓️ <b>Resumo da semana</b> — " + DIA_MES.format(primeiroDia) + " a " + DIA_MES.format(ultimoDia);
    }

    private static String contagem(int quantidade, String singular, String plural) {
        return quantidade + " " + (quantidade == 1 ? singular : plural);
    }
}
