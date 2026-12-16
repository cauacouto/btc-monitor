package com.example.bc_monitor.service;

import com.example.bc_monitor.dto.ResumoMoeda;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GraficoResumoTest {

    /** 24 fechamentos horários indo de {@code de} até {@code ate}, com uma onda no meio. */
    private static List<BigDecimal> horas(double de, double ate) {
        List<BigDecimal> valores = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            double base = de + (ate - de) * i / 23.0;
            valores.add(BigDecimal.valueOf(base * (1 + 0.006 * Math.sin(i / 2.5))));
        }
        return valores;
    }

    private static ResumoMoeda moeda(String simbolo, double abertura, double fechamento, String volume) {
        double max = Math.max(abertura, fechamento) * 1.012;
        double min = Math.min(abertura, fechamento) * 0.988;
        return new ResumoMoeda(simbolo, BigDecimal.valueOf(abertura), BigDecimal.valueOf(max), BigDecimal.valueOf(min),
                BigDecimal.valueOf(fechamento), new BigDecimal(volume), horas(abertura, fechamento));
    }

    static List<ResumoMoeda> exemplo() {
        return List.of(
                moeda("BTCUSDT", 91500, 93120.55, "1850000000"),
                moeda("ETHUSDT", 3120.4, 3051.9, "920000000"),
                moeda("SOLUSDT", 140.25, 146.8, "410000000"),
                moeda("BNBUSDT", 612.3, 611.1, "95000000"),
                moeda("XRPUSDT", 2.1834, 2.1201, "380000000"));
    }

    @Test
    void desenhaPngComUmaLinhaPorMoeda() throws IOException {
        byte[] png = GraficoResumo.desenhar(LocalDate.of(2026, 12, 7), exemplo(), 3);

        BufferedImage imagem = ImageIO.read(new ByteArrayInputStream(png));
        assertThat(imagem.getWidth()).isEqualTo(GraficoResumo.LARGURA);
        assertThat(imagem.getHeight()).isEqualTo(190 + 5 * 150 + 110);

        // prévia para olhar: ./mvnw test -Dtest=GraficoResumoTest -Dgrafico.saida=resumo.png
        String saida = System.getProperty("grafico.saida");
        if (saida != null) {
            Files.write(Path.of(saida), png);
        }
    }

    @Test
    void cartaoDiarioNaoMuda() {
        byte[] diario = GraficoResumo.desenhar(LocalDate.of(2026, 12, 7), exemplo(), 3);
        byte[] explicito = GraficoResumo.desenhar("Resumo do mercado cripto",
                "07/12/2026  ·  fechamento 21h (Brasília)  ·  Binance, cotação em USDT", exemplo(), "Alertas no dia ", 3);

        assertThat(diario).isEqualTo(explicito);
    }

    @Test
    void desenhaCartaoDaSemana() throws IOException {
        byte[] png = GraficoResumo.desenhar("Resumo da semana",
                "13/12 a 19/12  ·  até sábado 21h (Brasília)  ·  Binance, cotação em USDT", exemplo(), "Alertas na semana ", 12);

        BufferedImage imagem = ImageIO.read(new ByteArrayInputStream(png));
        assertThat(imagem.getWidth()).isEqualTo(GraficoResumo.LARGURA);
        assertThat(imagem.getHeight()).isEqualTo(190 + 5 * 150 + 110);
    }

    @Test
    void moedaDesconhecidaGanhaCorEstavel() {
        assertThat(GraficoResumo.corDaMoeda("PEPE")).isEqualTo(GraficoResumo.corDaMoeda("PEPE"));
    }

    @Test
    void desenhaMesmoComMoedaSemHistoricoHorario() {
        ResumoMoeda semHoras = new ResumoMoeda("BTCUSDT", BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN,
                BigDecimal.TEN, BigDecimal.ONE, List.of());

        assertThat(GraficoResumo.desenhar(LocalDate.of(2026, 12, 7), List.of(semHoras), 0)).isNotEmpty();
    }
}
