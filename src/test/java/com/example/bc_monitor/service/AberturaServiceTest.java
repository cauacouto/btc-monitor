package com.example.bc_monitor.service;

import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.client.TelegramClient.TelegramIndisponivelException;
import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.RespostaIA;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.entity.Publicacao;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.enums.TipoPublicacao;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.PublicacaoRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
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

class AberturaServiceTest {

    private static final LocalDate DIA = LocalDate.of(2026, 12, 14);
    private static final Instant INICIO = DIA.atStartOfDay(ZoneOffset.UTC).toInstant();
    private static final Instant AGORA = Instant.parse("2026-12-14T12:00:30Z");

    private final BinanceClient binance = mock(BinanceClient.class);
    private final AlertaRepository alertas = mock(AlertaRepository.class);
    private final PublicacaoRepository publicacoes = mock(PublicacaoRepository.class);
    private final RoteadorIA roteador = mock(RoteadorIA.class);
    private final TelegramClient telegram = mock(TelegramClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private AberturaService service(Instant agora) {
        return new AberturaService(binance, alertas, publicacoes, roteador, telegram,
                Clock.fixed(agora, ZoneOffset.UTC), List.of("BTCUSDT", "ETHUSDT"), new Metricas(registry));
    }

    private static BinanceKline candleDoDia(Instant abertoEm, String abertura, String atual) {
        return new BinanceKline(abertoEm, new BigDecimal(abertura), new BigDecimal(atual), new BigDecimal(atual),
                new BigDecimal(atual), abertoEm.plus(Duration.ofDays(1)).minusMillis(1), new BigDecimal("1000000"));
    }

    private double contador(String resultado) {
        var c = registry.find("btc.aberturas").tag("resultado", resultado).counter();
        return c == null ? 0 : c.count();
    }

    @BeforeEach
    void preparar() {
        when(telegram.ativo()).thenReturn(true);
        when(publicacoes.existsByTipoAndReferencia(TipoPublicacao.ABERTURA, DIA)).thenReturn(false);
        when(binance.buscarKlines("BTCUSDT", "1d", INICIO, 1)).thenReturn(List.of(candleDoDia(INICIO, "47321.62", "47701.18")));
        when(binance.buscarKlines("ETHUSDT", "1d", INICIO, 1)).thenReturn(List.of(candleDoDia(INICIO, "1458.13", "1452.30")));
        when(alertas.findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(INICIO, AGORA))
                .thenReturn(List.of(new Alerta("BTCUSDT", Movimento.SUBIU, new BigDecimal("46700"), new BigDecimal("47700"),
                        new BigDecimal("2.1413"), 60, Instant.parse("2026-12-14T06:12:00Z"))));
        when(roteador.gerar(anyString(), anyString()))
                .thenReturn(Optional.of(new RespostaIA("groq", "openai/gpt-oss-120b", "Noite de leve alta, com o BTC na frente.")));
    }

    @Test
    void publicaUmaVezComDadosAlertasEIa() {
        assertThat(service(AGORA).publicar(DIA)).isTrue();

        ArgumentCaptor<String> enviado = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviar(enviado.capture());
        assertThat(enviado.getValue())
                .contains("<b>BTC</b> US$ 47.701,18 ▲ +0,80%")
                .contains("<b>ETH</b> US$ 1.452,30 ▼ −0,40%")
                .contains("• BTC subiu 2,14% às 03:12")
                .contains("🤖 Noite de leve alta, com o BTC na frente.");

        ArgumentCaptor<Publicacao> salvo = ArgumentCaptor.forClass(Publicacao.class);
        verify(publicacoes).save(salvo.capture());
        assertThat(salvo.getValue().getTipo()).isEqualTo(TipoPublicacao.ABERTURA);
        assertThat(salvo.getValue().getReferencia()).isEqualTo(DIA);
        assertThat(salvo.getValue().getTexto()).isEqualTo(enviado.getValue());
        assertThat(salvo.getValue().getProvedor()).isEqualTo("groq");
        assertThat(salvo.getValue().getModelo()).isEqualTo("openai/gpt-oss-120b");
        assertThat(salvo.getValue().getEnviadoEm()).isEqualTo(AGORA);
        assertThat(contador(Metricas.ENVIADO)).isEqualTo(1);
    }

    @Test
    void naoPublicaDeNovoSeJaSaiu() {
        when(publicacoes.existsByTipoAndReferencia(TipoPublicacao.ABERTURA, DIA)).thenReturn(true);

        assertThat(service(AGORA).publicar(DIA)).isFalse();

        verifyNoInteractions(binance);
        verify(telegram, never()).enviar(anyString());
        verify(publicacoes, never()).save(any());
    }

    @Test
    void foraDaJanelaNaoPublica() {
        assertThat(service(Instant.parse("2026-12-14T11:59:59Z")).publicar(DIA)).isFalse();
        assertThat(service(Instant.parse("2026-12-14T13:00:00Z")).publicar(DIA)).isFalse();

        verify(telegram, never()).enviar(anyString());
        verify(publicacoes, never()).save(any());
    }

    @Test
    void telegramDesligadoNaoEnviaNemGrava() {
        when(telegram.ativo()).thenReturn(false);

        assertThat(service(AGORA).publicar(DIA)).isFalse();

        verify(telegram, never()).enviar(anyString());
        verify(publicacoes, never()).save(any());
    }

    @Test
    void semIaSaiSemAFrase() {
        when(roteador.gerar(anyString(), anyString())).thenReturn(Optional.empty());

        assertThat(service(AGORA).publicar(DIA)).isTrue();

        ArgumentCaptor<String> enviado = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviar(enviado.capture());
        assertThat(enviado.getValue()).doesNotContain("🤖");
        ArgumentCaptor<Publicacao> salvo = ArgumentCaptor.forClass(Publicacao.class);
        verify(publicacoes).save(salvo.capture());
        assertThat(salvo.getValue().getProvedor()).isNull();
        assertThat(salvo.getValue().getModelo()).isNull();
    }

    @Test
    void ignoraCandleDeOutroDiaOuAberturaZero() {
        Instant ontem = INICIO.minus(Duration.ofDays(1));
        when(binance.buscarKlines("BTCUSDT", "1d", INICIO, 1)).thenReturn(List.of(candleDoDia(ontem, "47000", "47701.18")));
        when(binance.buscarKlines("ETHUSDT", "1d", INICIO, 1)).thenReturn(List.of(candleDoDia(INICIO, "0", "1452.30")));

        assertThat(service(AGORA).publicar(DIA)).isFalse();

        verify(telegram, never()).enviar(anyString());
        verify(publicacoes, never()).save(any());
        assertThat(contador(Metricas.SEM_DADOS)).isEqualTo(1);
    }

    @Test
    void falhaDoTelegramNaoGravaETentaDepois() {
        doThrow(new TelegramIndisponivelException("timeout")).when(telegram).enviar(anyString());

        assertThatThrownBy(() -> service(AGORA).publicar(DIA)).isInstanceOf(TelegramIndisponivelException.class);

        verify(publicacoes, never()).save(any());
    }

    @Test
    void falhaDaBinanceNumaMoedaNaoDerrubaAsOutras() {
        when(binance.buscarKlines(eq("BTCUSDT"), eq("1d"), eq(INICIO), eq(1))).thenThrow(new RestClientException("451"));

        assertThat(service(AGORA).publicar(DIA)).isTrue();

        ArgumentCaptor<String> enviado = ArgumentCaptor.forClass(String.class);
        verify(telegram).enviar(enviado.capture());
        assertThat(enviado.getValue()).contains("<b>ETH</b>").doesNotContain("<b>BTC</b>");
    }
}
