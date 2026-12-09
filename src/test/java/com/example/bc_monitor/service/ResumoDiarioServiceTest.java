package com.example.bc_monitor.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.client.TelegramClient.TelegramIndisponivelException;
import com.example.bc_monitor.client.TelegramClient.TelegramRecusouException;
import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.RespostaIA;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.entity.ResumoDiario;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.ResumoDiarioRepository;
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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ResumoDiarioServiceTest {

    private static final LocalDate DIA = LocalDate.of(2026, 12, 7);
    private static final Instant INICIO = DIA.atStartOfDay(ZoneOffset.UTC).toInstant();
    private static final Instant FIM = INICIO.plus(Duration.ofDays(1));

    private final BinanceClient binance = mock(BinanceClient.class);
    private final AlertaRepository alertas = mock(AlertaRepository.class);
    private final ResumoDiarioRepository resumos = mock(ResumoDiarioRepository.class);
    private final RoteadorIA roteador = mock(RoteadorIA.class);
    private final TelegramClient telegram = mock(TelegramClient.class);

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private ResumoDiarioService service(Instant agora) {
        return new ResumoDiarioService(binance, alertas, resumos, roteador, telegram,
                Clock.fixed(agora, ZoneOffset.UTC), List.of("BTCUSDT", "ETHUSDT"), new Metricas(registry));
    }

    private ResumoDiarioService service() {
        return service(FIM.plus(Duration.ofMinutes(5)));
    }

    private static BinanceKline candle(Instant abertoEm, Duration duracao, String abertura, String fechamento) {
        BigDecimal a = new BigDecimal(abertura);
        BigDecimal f = new BigDecimal(fechamento);
        return new BinanceKline(abertoEm, a, a.max(f).add(BigDecimal.ONE), a.min(f).subtract(BigDecimal.ONE), f,
                abertoEm.plus(duracao).minusMillis(1), new BigDecimal("1500000000"));
    }

    private void binanceComDados() {
        when(binance.buscarKlines(eq("BTCUSDT"), eq("1d"), eq(INICIO), eq(1)))
                .thenReturn(List.of(candle(INICIO, Duration.ofDays(1), "90000", "91800")));
        when(binance.buscarKlines(eq("ETHUSDT"), eq("1d"), eq(INICIO), eq(1)))
                .thenReturn(List.of(candle(INICIO, Duration.ofDays(1), "3000", "2940")));
        List<BinanceKline> horas = new ArrayList<>();
        for (int h = 0; h < 24; h++) {
            horas.add(candle(INICIO.plus(Duration.ofHours(h)), Duration.ofHours(1), "100", String.valueOf(100 + h)));
        }
        when(binance.buscarKlines(anyString(), eq("1h"), eq(INICIO), eq(24))).thenReturn(horas);
    }

    @BeforeEach
    void preparar() {
        when(telegram.ativo()).thenReturn(true);
        when(resumos.existsByData(DIA)).thenReturn(false);
        when(alertas.findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(INICIO, FIM))
                .thenReturn(List.of(new Alerta("SOLUSDT", Movimento.SUBIU, new BigDecimal("140"), new BigDecimal("144"),
                        new BigDecimal("2.8571"), 60, INICIO.plus(Duration.ofHours(17)))));
    }

    private ResumoDiario resumoGravado() {
        ArgumentCaptor<ResumoDiario> gravado = ArgumentCaptor.forClass(ResumoDiario.class);
        verify(resumos).save(gravado.capture());
        return gravado.getValue();
    }

    private String textoEnviado() {
        ArgumentCaptor<String> texto = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviar(texto.capture());
        return texto.getValue();
    }

    @Test
    void comIaEnviaImagemEAnaliseEGrava() {
        binanceComDados();
        when(roteador.gerar(anyString(), anyString()))
                .thenReturn(Optional.of(new RespostaIA("groq", "openai/gpt-oss-120b", "O BTC subiu 2,00% no dia.")));

        assertThat(service().gerar(DIA)).isTrue();

        // cabe na legenda: imagem e resumo numa mensagem só
        ArgumentCaptor<String> legenda = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviarFoto(any(byte[].class), legenda.capture());
        verify(telegram, never()).enviar(anyString());
        assertThat(legenda.getValue())
                .contains("Resumo do dia 07/12/2026", "O BTC subiu 2,00% no dia.", "Alertas do dia", "📈 SOL +2,86% em 60 min, às 14:00")
                .contains("gerado por IA")
                .doesNotContain("🟢");
        ResumoDiario resumo = resumoGravado();
        assertThat(resumo.getData()).isEqualTo(DIA);
        assertThat(registry.counter("btc.resumos", "resultado", Metricas.ENVIADO).count()).isEqualTo(1);
        assertThat(resumo.getProvedor()).isEqualTo("groq");
        assertThat(resumo.getEnviadoEm()).isNotNull();
    }

    @Test
    void textoMaiorQueALegendaVaiEmSeguidaDaImagem() {
        binanceComDados();
        String longa = "O mercado andou de lado durante todo o dia. ".repeat(30);
        when(roteador.gerar(anyString(), anyString())).thenReturn(Optional.of(new RespostaIA("groq", "m", longa)));

        assertThat(service().gerar(DIA)).isTrue();

        verify(telegram).enviarFoto(any(byte[].class), eq(MensagemResumo.legendaImagem(DIA)));
        assertThat(textoEnviado()).contains("O mercado andou de lado").doesNotContain("🟢");
    }

    @Test
    void mandaOsNumerosDoDiaParaAIa() {
        binanceComDados();
        when(roteador.gerar(anyString(), anyString())).thenReturn(Optional.empty());

        service().gerar(DIA);

        ArgumentCaptor<String> dados = ArgumentCaptor.forClass(String.class);
        verify(roteador).gerar(eq(MensagemResumo.SISTEMA), dados.capture());
        assertThat(dados.getValue())
                .contains("\"moeda\":\"BTC\"", "\"variacao_dia_pct\":\"+2,00%\"", "\"moeda\":\"ETH\"", "\"variacao_dia_pct\":\"−2,00%\"")
                .contains("\"direcao\":\"alta\"", "\"hora_brasilia\":\"14:00\"");
    }

    @Test
    void semIaOResumoSaiSoComNumeros() {
        binanceComDados();
        when(roteador.gerar(anyString(), anyString())).thenReturn(Optional.empty());

        assertThat(service().gerar(DIA)).isTrue();

        ArgumentCaptor<String> legenda = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviarFoto(any(byte[].class), legenda.capture());
        assertThat(legenda.getValue()).contains("Análise automática indisponível hoje.").doesNotContain("gerado por IA");
        assertThat(resumoGravado().getProvedor()).isNull();
    }

    @Test
    void imagemRecusadaPoeOsNumerosNoTexto() {
        binanceComDados();
        when(roteador.gerar(anyString(), anyString())).thenReturn(Optional.empty());
        doThrow(new TelegramRecusouException("HTTP 400: PHOTO_INVALID")).when(telegram).enviarFoto(any(), anyString());

        assertThat(service().gerar(DIA)).isTrue();

        assertThat(textoEnviado()).contains("🟢 <b>BTC</b> US$ 91.800,00  +2,00%", "🔴 <b>ETH</b>");
    }

    @Test
    void telegramForaDoArNaoGravaParaTentarDeNovo() {
        binanceComDados();
        when(roteador.gerar(anyString(), anyString())).thenReturn(Optional.empty());
        doThrow(new TelegramIndisponivelException("HTTP 502")).when(telegram).enviarFoto(any(), anyString());

        assertThatThrownBy(() -> service().gerar(DIA)).isInstanceOf(TelegramIndisponivelException.class);

        verify(resumos, never()).save(any());
    }

    @Test
    void resumoJaEnviadoNaoFazNada() {
        when(resumos.existsByData(DIA)).thenReturn(true);

        assertThat(service().gerar(DIA)).isFalse();

        verifyNoInteractions(binance, roteador);
        verify(telegram, never()).enviar(anyString());
    }

    @Test
    void diaQueAindaNaoFechouNaoGera() {
        assertThat(service(FIM.minusSeconds(60)).gerar(DIA)).isFalse();

        verifyNoInteractions(binance, roteador);
    }

    @Test
    void semDadosDaBinanceNaoEnviaNemGrava() {
        when(binance.buscarKlines(anyString(), anyString(), any(Instant.class), anyInt())).thenReturn(List.of());

        assertThat(service().gerar(DIA)).isFalse();

        verifyNoInteractions(roteador);
        verify(telegram, never()).enviar(anyString());
        verify(resumos, never()).save(any());
    }

    @Test
    void ontemEOUltimoDiaUtcCompleto() {
        // 23:30 de Brasília do dia 7 = 02:30 UTC do dia 8 → ontem UTC é dia 7
        assertThat(service(Instant.parse("2026-12-08T02:30:00Z")).ontem()).isEqualTo(DIA);
    }
}
