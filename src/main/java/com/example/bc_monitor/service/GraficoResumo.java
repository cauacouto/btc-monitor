package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.ResumoMoeda;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Desenha o cartão do resumo diário (PNG, tema escuro) com Java2D, sem biblioteca externa.
 * Uma linha por moeda: selo com a cor da moeda, preço de fechamento, variação do dia,
 * mini gráfico das 24 horas e a faixa mínima–máxima com o fechamento marcado.
 * Todos os números vêm do backend; nada aqui passa pela IA.
 */
public final class GraficoResumo {

    static final int LARGURA = 1080;
    private static final int MARGEM = 56;
    private static final int TOPO = 190;
    private static final int ALTURA_LINHA = 150;
    private static final int RODAPE = 110;

    private static final Color FUNDO = new Color(0x0E1116);
    private static final Color CARTAO = new Color(0x161B22);
    private static final Color BORDA = new Color(0x262C36);
    private static final Color TEXTO = new Color(0xE6EDF3);
    private static final Color TEXTO_FRACO = new Color(0x8B949E);
    private static final Color ALTA = new Color(0x3FB950);
    private static final Color QUEDA = new Color(0xF85149);

    /** Cor de cada moeda conhecida; as outras ganham uma cor derivada do nome. */
    private static final Map<String, Color> CORES = Map.of(
            "BTC", new Color(0xF7931A),
            "ETH", new Color(0x627EEA),
            "SOL", new Color(0x9945FF),
            "BNB", new Color(0xF3BA2F),
            "XRP", new Color(0x00AAE4),
            "DOGE", new Color(0xC2A633),
            "ADA", new Color(0x2A71D0)
    );

    private static final Map<String, String> NOMES = Map.of(
            "BTC", "Bitcoin",
            "ETH", "Ethereum",
            "SOL", "Solana",
            "BNB", "BNB",
            "XRP", "XRP",
            "DOGE", "Dogecoin",
            "ADA", "Cardano"
    );

    private static final DateTimeFormatter DATA = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private GraficoResumo() { }

    /** Cartão do resumo diário. */
    public static byte[] desenhar(LocalDate dia, List<ResumoMoeda> moedas, int alertas) {
        return desenhar("Resumo do mercado cripto",
                DATA.format(dia) + "  ·  fechamento 21h (Brasília)  ·  Binance, cotação em USDT",
                moedas, "Alertas no dia ", alertas);
    }

    /**
     * Cartão com título, subtítulo e rótulo da contagem do rodapé à escolha (resumo diário ou da semana).
     * As linhas das moedas são as mesmas: o período vem dos números de cada {@link ResumoMoeda}.
     */
    public static byte[] desenhar(String titulo, String subtitulo, List<ResumoMoeda> moedas,
                                  String rotuloContagem, int contagem) {
        int altura = TOPO + moedas.size() * ALTURA_LINHA + RODAPE;
        BufferedImage imagem = new BufferedImage(LARGURA, altura, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = imagem.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

            g.setColor(FUNDO);
            g.fillRect(0, 0, LARGURA, altura);

            cabecalho(g, titulo, subtitulo);
            for (int i = 0; i < moedas.size(); i++) {
                linha(g, moedas.get(i), TOPO + i * ALTURA_LINHA);
            }
            rodape(g, moedas, rotuloContagem, contagem, altura);
        } finally {
            g.dispose();
        }
        return png(imagem);
    }

    private static void cabecalho(Graphics2D g, String titulo, String subtitulo) {
        g.setColor(TEXTO);
        g.setFont(fonte(Font.BOLD, 44));
        g.drawString(titulo, MARGEM, 92);

        g.setColor(TEXTO_FRACO);
        g.setFont(fonte(Font.PLAIN, 24));
        g.drawString(subtitulo, MARGEM, 136);
    }

    private static void linha(Graphics2D g, ResumoMoeda moeda, int y) {
        int alturaCartao = ALTURA_LINHA - 18;
        g.setColor(CARTAO);
        g.fill(new RoundRectangle2D.Double(MARGEM - 16, y, LARGURA - 2 * (MARGEM - 16), alturaCartao, 28, 28));
        g.setColor(BORDA);
        g.setStroke(new BasicStroke(1.5f));
        g.draw(new RoundRectangle2D.Double(MARGEM - 16, y, LARGURA - 2 * (MARGEM - 16), alturaCartao, 28, 28));

        int centro = y + alturaCartao / 2;
        boolean subiu = moeda.variacaoPercentual().signum() >= 0;
        Color corVariacao = subiu ? ALTA : QUEDA;

        // selo da moeda
        int raio = 34;
        Color corMoeda = corDaMoeda(moeda.ticker());
        g.setColor(corMoeda);
        g.fillOval(MARGEM, centro - raio, raio * 2, raio * 2);
        g.setColor(contrasteSobre(corMoeda));
        g.setFont(fonte(Font.BOLD, moeda.ticker().length() > 3 ? 18 : 22));
        centralizar(g, moeda.ticker(), MARGEM + raio, centro);

        // nome, preço e volume
        int xTexto = MARGEM + raio * 2 + 24;
        g.setColor(TEXTO);
        g.setFont(fonte(Font.BOLD, 30));
        g.drawString(MensagemAlerta.preco(moeda.fechamento()), xTexto, centro - 6);
        g.setColor(TEXTO_FRACO);
        g.setFont(fonte(Font.PLAIN, 20));
        String nome = NOMES.getOrDefault(moeda.ticker(), moeda.ticker());
        g.drawString(nome + "  ·  vol. " + MensagemResumo.volume(moeda.volumeQuote()), xTexto, centro + 26);

        // variação do dia, em pílula
        String variacao = MensagemResumo.percentualComSinal(moeda.variacaoPercentual());
        g.setFont(fonte(Font.BOLD, 24));
        FontMetrics fm = g.getFontMetrics();
        int larguraPilula = fm.stringWidth(variacao) + 32;
        int xPilula = 470;
        g.setColor(new Color(corVariacao.getRed(), corVariacao.getGreen(), corVariacao.getBlue(), 40));
        g.fill(new RoundRectangle2D.Double(xPilula, centro - 22, larguraPilula, 44, 44, 44));
        g.setColor(corVariacao);
        centralizar(g, variacao, xPilula + larguraPilula / 2, centro);

        // mini gráfico das 24 h
        int xGrafico = 640;
        int larguraGrafico = LARGURA - MARGEM - xGrafico;
        sparkline(g, moeda.fechamentosHorarios(), xGrafico, y + 20, larguraGrafico, alturaCartao - 72, corVariacao);

        // faixa mínima–máxima com o fechamento
        faixa(g, moeda, xGrafico, y + alturaCartao - 26, larguraGrafico);
    }

    private static void sparkline(Graphics2D g, List<BigDecimal> valores, int x, int y, int largura, int altura, Color cor) {
        if (valores.size() < 2) {
            return;
        }
        double min = valores.stream().mapToDouble(BigDecimal::doubleValue).min().orElse(0);
        double max = valores.stream().mapToDouble(BigDecimal::doubleValue).max().orElse(0);
        double faixa = max - min == 0 ? 1 : max - min;

        Path2D.Double linha = new Path2D.Double();
        for (int i = 0; i < valores.size(); i++) {
            double px = x + (double) i * largura / (valores.size() - 1);
            double py = y + altura - (valores.get(i).doubleValue() - min) / faixa * altura;
            if (i == 0) {
                linha.moveTo(px, py);
            } else {
                linha.lineTo(px, py);
            }
        }

        Path2D.Double area = new Path2D.Double(linha);
        area.lineTo(x + largura, y + altura);
        area.lineTo(x, y + altura);
        area.closePath();
        g.setPaint(new GradientPaint(0, y, new Color(cor.getRed(), cor.getGreen(), cor.getBlue(), 90),
                0, y + altura, new Color(cor.getRed(), cor.getGreen(), cor.getBlue(), 0)));
        g.fill(area);

        g.setColor(cor);
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(linha);

        // ponto no último fechamento
        double ultimoY = y + altura - (valores.getLast().doubleValue() - min) / faixa * altura;
        g.fillOval(x + largura - 6, (int) ultimoY - 6, 12, 12);
    }

    private static void faixa(Graphics2D g, ResumoMoeda moeda, int x, int y, int largura) {
        g.setFont(fonte(Font.PLAIN, 16));
        FontMetrics fm = g.getFontMetrics();
        String minimo = "mín " + MensagemAlerta.preco(moeda.minima()).replace("US$ ", "");
        String maximo = "máx " + MensagemAlerta.preco(moeda.maxima()).replace("US$ ", "");
        int xBarra = x + fm.stringWidth(minimo) + 12;
        int larguraBarra = largura - fm.stringWidth(minimo) - fm.stringWidth(maximo) - 24;

        g.setColor(TEXTO_FRACO);
        g.drawString(minimo, x, y + 6);
        g.drawString(maximo, x + largura - fm.stringWidth(maximo), y + 6);

        g.setColor(BORDA);
        g.fill(new RoundRectangle2D.Double(xBarra, y - 3, larguraBarra, 6, 6, 6));

        double faixa = moeda.maxima().subtract(moeda.minima()).doubleValue();
        double posicao = faixa == 0 ? 0.5 : moeda.fechamento().subtract(moeda.minima()).doubleValue() / faixa;
        int xMarca = xBarra + (int) Math.round(posicao * larguraBarra);
        g.setColor(TEXTO);
        g.fillOval(xMarca - 7, y - 7, 14, 14);
    }

    private static void rodape(Graphics2D g, List<ResumoMoeda> moedas, String rotuloContagem, int contagem, int altura) {
        int y = altura - RODAPE + 50;
        g.setFont(fonte(Font.PLAIN, 22));
        int x = MARGEM;

        if (!moedas.isEmpty()) {
            ResumoMoeda alta = moedas.stream().max(Comparator.comparing(ResumoMoeda::variacaoPercentual)).orElseThrow();
            ResumoMoeda queda = moedas.stream().min(Comparator.comparing(ResumoMoeda::variacaoPercentual)).orElseThrow();
            x = destaque(g, "Maior alta ", alta.ticker() + " " + MensagemResumo.percentualComSinal(alta.variacaoPercentual()),
                    corDaVariacao(alta), x, y);
            x = destaque(g, "Maior queda ", queda.ticker() + " " + MensagemResumo.percentualComSinal(queda.variacaoPercentual()),
                    corDaVariacao(queda), x, y);
        }
        destaque(g, rotuloContagem, String.valueOf(contagem), TEXTO, x, y);
    }

    private static int destaque(Graphics2D g, String rotulo, String valor, Color cor, int x, int y) {
        FontMetrics fm = g.getFontMetrics();
        g.setColor(TEXTO_FRACO);
        g.drawString(rotulo, x, y);
        int xValor = x + fm.stringWidth(rotulo);
        g.setColor(cor);
        g.drawString(valor, xValor, y);
        return xValor + fm.stringWidth(valor) + 40;
    }

    private static Color corDaVariacao(ResumoMoeda moeda) {
        return moeda.variacaoPercentual().signum() >= 0 ? ALTA : QUEDA;
    }

    static Color corDaMoeda(String ticker) {
        Color conhecida = CORES.get(ticker);
        if (conhecida != null) {
            return conhecida;
        }
        float matiz = (ticker.hashCode() & 0xFFFF) / (float) 0xFFFF;
        return Color.getHSBColor(matiz, 0.55f, 0.85f);
    }

    /** Texto preto em cor clara, branco em cor escura (luminância percebida). */
    private static Color contrasteSobre(Color fundo) {
        double luminancia = 0.299 * fundo.getRed() + 0.587 * fundo.getGreen() + 0.114 * fundo.getBlue();
        return luminancia > 150 ? new Color(0x111111) : Color.WHITE;
    }

    private static void centralizar(Graphics2D g, String texto, int cx, int cy) {
        FontMetrics fm = g.getFontMetrics();
        g.drawString(texto, cx - fm.stringWidth(texto) / 2, cy + (fm.getAscent() - fm.getDescent()) / 2);
    }

    private static Font fonte(int estilo, int tamanho) {
        return new Font(Font.SANS_SERIF, estilo, tamanho);
    }

    private static byte[] png(BufferedImage imagem) {
        try (ByteArrayOutputStream saida = new ByteArrayOutputStream()) {
            ImageIO.write(imagem, "png", saida);
            return saida.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("falha ao gerar o PNG do resumo", e);
        }
    }
}
