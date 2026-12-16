package com.example.bc_monitor.service;

import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.client.TelegramClient.TelegramIndisponivelException;
import com.example.bc_monitor.client.TelegramClient.TelegramRecusouException;
import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.RespostaIA;
import com.example.bc_monitor.entity.Publicacao;
import com.example.bc_monitor.enums.TipoPublicacao;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.MarcoRepository;
import com.example.bc_monitor.repository.PublicacaoRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ResumoSemanalServiceTest {

    private static final LocalDate DIA = LocalDate.of(2026, 12, 20); // domingo
    private static final Instant INICIO = Instant.parse("2026-12-13T00:00:00Z");
    private static final Instant FIM = Instant.parse("2026-12-20T00:00:00Z");
    private static final Instant AGORA = Instant.parse("2026-12-20T13:00:30Z");

    private final BinanceClient binance = mock(BinanceClient.class);
    private final AlertaRepository alertas = mock(AlertaRepository.class);
    private final MarcoRepository marcos = mock(MarcoRepository.class);
    private final PublicacaoRepository publicacoes = mock(PublicacaoRepository.class);
    private final RoteadorIA roteador = mock(RoteadorIA.class);
    private final TelegramClient telegram = mock(TelegramClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private ResumoSemanalService service(Instant agora) {
        return new ResumoSemanalService(binance, alertas, marcos, publicacoes, roteador, telegram,
                Clock.fixed(agora, ZoneOffset.UTC), List.of("BTCUSDT", "ETHUSDT"), new Metricas(registry));
    }

    private static BinanceKline candle(Instant abertoEm, Duration duracao, String abertura, String fechamento) {
        BigDecimal a = new BigDecimal(abertura);
        BigDecimal f = new BigDecimal(fechamento);
        return new BinanceKline(abertoEm, a, a.max(f).add(BigDecimal.ONE), a.min(f).subtract(BigDecimal.ONE), f,
                abertoEm.plus(duracao).minusMillis(1), new BigDecimal("1000000000"));
    }

    /** 7 candles diários indo de {@code abertura} a {@code fechamento}. */
    private static List<BinanceKline> semana(String abertura, String fechamento) {
        BigDecimal a = new BigDecimal(abertura);
        BigDecimal passo = new BigDecimal(fechamento).subtract(a).divide(BigDecimal.valueOf(7), 8, java.math.RoundingMode.HALF_UP);
        List<BinanceKline> dias = new ArrayList<>();
        for (int d = 0; d < 7; d++) {
            BigDecimal ab = a.add(passo.multiply(BigDecimal.valueOf(d)));
            dias.add(candle(INICIO.plus(Duration.ofDays(d)), Duration.ofDays(1), ab.toPlainString(), ab.add(passo).toPlainString()));
        }
        return dias;
    }

    private static List<BinanceKline> quatroHoras() {
        List<BinanceKline> velas = new ArrayList<>();
        for (int h = 0; h < 42; h++) {
            velas.add(candle(INICIO.plus(Duration.ofHours(4L * h)), Duration.ofHours(4), "100", String.valueOf(100 + h)));
        }
        return velas;
    }

    private double contador(String resultado) {
        var c = registry.find("btc.semanais").tag("resultado", resultado).counter();
        return c == null ? 0 : c.count();
    }

    @BeforeEach
    void preparar() {
        when(telegram.ativo()).thenReturn(true);
        when(publicacoes.existsByTipoAndReferencia(TipoPublicacao.SEMANAL, DIA)).thenReturn(false);
        when(binance.buscarKlines("BTCUSDT", "1d", INICIO, 7)).thenReturn(semana("90000", "93500"));
        when(binance.buscarKlines("ETHUSDT", "1d", INICIO, 7)).thenReturn(semana("3000", "2910"));
        when(binance.buscarKlines(anyString(), eq("4h"), eq(INICIO), eq(42))).thenReturn(quatroHoras());
        when(alertas.countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(INICIO, FIM)).thenReturn(12L);
        when(marcos.countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(INICIO, FIM)).thenReturn(9L);
        when(roteador.gerar(anyString(), anyString()))
                .thenReturn(Optional.of(new RespostaIA("groq", "openai/gpt-oss-120b", "Semana de alta para o BTC.")));
    }

    @Test
    void publicaComImagemEGrava() {
        assertThat(service(AGORA).publicar(DIA)).isTrue();

        ArgumentCaptor<byte[]> png = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<String> legenda = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviarFoto(png.capture(), legenda.capture());
        assertThat(png.getValue()).isNotEmpty();
        assertThat(legenda.getValue())
                .contains("Resumo da semana</b> — 13/12 a 19/12")
                .contains("🏆 Melhor: <b>BTC</b>")
                .contains("📉 Pior: <b>ETH</b>")
                .contains("Semana de alta para o BTC.");

        ArgumentCaptor<Publicacao> salvo = ArgumentCaptor.forClass(Publicacao.class);
        verify(publicacoes).save(salvo.capture());
        assertThat(salvo.getValue().getTipo()).isEqualTo(TipoPublicacao.SEMANAL);
        assertThat(salvo.getValue().getReferencia()).isEqualTo(DIA);
        assertThat(salvo.getValue().getTexto()).isEqualTo(legenda.getValue());
        assertThat(salvo.getValue().getProvedor()).isEqualTo("groq");
        assertThat(salvo.getValue().getEnviadoEm()).isEqualTo(AGORA);
        assertThat(contador(Metricas.ENVIADO)).isEqualTo(1);
    }

    @Test
    void naoPublicaDeNovoNaMesmaSemana() {
        when(publicacoes.existsByTipoAndReferencia(TipoPublicacao.SEMANAL, DIA)).thenReturn(true);

        assertThat(service(AGORA).publicar(DIA)).isFalse();

        verifyNoInteractions(binance);
        verify(telegram, never()).enviarFoto(any(), anyString());
        verify(telegram, never()).enviar(anyString());
    }

    @Test
    void foraDoDomingoOuDoHorarioNaoPublica() {
        LocalDate sabado = DIA.minusDays(1);
        assertThat(service(Instant.parse("2026-12-19T13:00:30Z")).publicar(sabado)).isFalse();
        assertThat(service(Instant.parse("2026-12-20T12:59:59Z")).publicar(DIA)).isFalse();
        assertThat(service(Instant.parse("2026-12-20T14:00:00Z")).publicar(DIA)).isFalse();

        verify(telegram, never()).enviarFoto(any(), anyString());
        verify(telegram, never()).enviar(anyString());
        verify(publicacoes, never()).save(any());
    }

    @Test
    void telegramDesligadoNaoEnviaNemGrava() {
        when(telegram.ativo()).thenReturn(false);

        assertThat(service(AGORA).publicar(DIA)).isFalse();

        verify(telegram, never()).enviarFoto(any(), anyString());
        verify(publicacoes, never()).save(any());
    }

    @Test
    void semanaIncompletaDeixaAMoedaDeFora() {
        when(binance.buscarKlines("BTCUSDT", "1d", INICIO, 7)).thenReturn(semana("90000", "93500").subList(0, 6));
        List<BinanceKline> eth = new ArrayList<>(semana("3000", "2910").subList(0, 6));
        eth.add(candle(INICIO.plus(Duration.ofDays(6)), Duration.ofDays(2), "2920", "2910")); // fecha depois de FIM
        when(binance.buscarKlines("ETHUSDT", "1d", INICIO, 7)).thenReturn(eth);

        assertThat(service(AGORA).publicar(DIA)).isFalse();

        verify(telegram, never()).enviarFoto(any(), anyString());
        verify(publicacoes, never()).save(any());
        assertThat(contador(Metricas.SEM_DADOS)).isEqualTo(1);
    }

    @Test
    void moedaFaltandoEsperaAProximaRodadaEAceitaNaUltima() {
        // falha passageira da Binance no BTC: às 10h não publica com o "Melhor" possivelmente errado;
        // na última rodada (10h30) sai com o que tiver
        when(binance.buscarKlines("BTCUSDT", "1d", INICIO, 7)).thenThrow(new org.springframework.web.client.RestClientException("timeout"));

        assertThat(service(AGORA).publicar(DIA)).isFalse();
        verify(telegram, never()).enviarFoto(any(), anyString());
        assertThat(contador(Metricas.SEM_DADOS)).isEqualTo(1);

        assertThat(service(Instant.parse("2026-12-20T13:30:30Z")).publicar(DIA)).isTrue();
        ArgumentCaptor<String> legenda = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviarFoto(any(), legenda.capture());
        assertThat(legenda.getValue()).contains("<b>ETH</b>").doesNotContain("<b>BTC</b>");
    }

    @Test
    void imagemRecusadaVaiSoTexto() {
        doThrow(new TelegramRecusouException("foto grande demais")).when(telegram).enviarFoto(any(), anyString());

        assertThat(service(AGORA).publicar(DIA)).isTrue();

        ArgumentCaptor<String> texto = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviar(texto.capture());
        assertThat(texto.getValue()).contains("<b>BTC</b> US$").contains("(amplitude");
        verify(publicacoes).save(any(Publicacao.class));
    }

    @Test
    void falhaDoTelegramNaoGrava() {
        doThrow(new TelegramIndisponivelException("timeout")).when(telegram).enviarFoto(any(), anyString());

        assertThatThrownBy(() -> service(AGORA).publicar(DIA)).isInstanceOf(TelegramIndisponivelException.class);

        verify(publicacoes, never()).save(any());
    }

    @Test
    void contaAlertasEMarcosDaSemana() {
        service(AGORA).publicar(DIA);

        ArgumentCaptor<String> legenda = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviarFoto(any(), legenda.capture());
        assertThat(legenda.getValue()).contains("🔔 12 alertas e 9 marcos de preço na semana");
    }
}
