package com.example.bc_monitor.config;

import com.example.bc_monitor.config.ObservabilidadeConfig.ConvencaoHttpSemSegredo;
import io.micrometer.common.KeyValue;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.mock.http.client.MockClientHttpRequest;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class ObservabilidadeConfigTest {

    private static final String TOKEN = "1234567890:AAsegredoDeTesteQueNaoPodeVazar_123456";

    private final ConvencaoHttpSemSegredo convencao = new ConvencaoHttpSemSegredo();

    private static ClientRequestObservationContext contexto(String url, String template) {
        ClientHttpRequest pedido = new MockClientHttpRequest(HttpMethod.POST, URI.create(url));
        ClientRequestObservationContext contexto = new ClientRequestObservationContext(pedido);
        contexto.setUriTemplate(template);
        return contexto;
    }

    private String todosOsValores(ClientRequestObservationContext ctx) {
        return convencao.getHighCardinalityKeyValues(ctx).stream().map(KeyValue::getValue).reduce("", String::concat)
                + convencao.getLowCardinalityKeyValues(ctx).stream().map(KeyValue::getValue).reduce("", String::concat);
    }

    @Test
    void spanDoTelegramNaoLevaOToken() {
        ClientRequestObservationContext ctx = contexto(
                "https://api.telegram.org/bot" + TOKEN + "/sendPhoto", "/bot{token}/sendPhoto");

        assertThat(todosOsValores(ctx)).doesNotContain("segredo").contains("/bot***/sendPhoto");
    }

    @Test
    void semTemplateAUriTambemEMascarada() {
        ClientRequestObservationContext ctx = contexto("https://api.telegram.org/bot" + TOKEN + "/sendMessage", null);

        assertThat(todosOsValores(ctx)).doesNotContain("segredo");
    }

    @Test
    void outrasUrlsFicamIntactas() {
        ClientRequestObservationContext ctx =
                contexto("https://api.binance.com/api/v3/klines?symbol=BTCUSDT", "/api/v3/klines?symbol={simbolo}");

        assertThat(convencao.getLowCardinalityKeyValues(ctx).stream().map(KeyValue::getValue))
                .contains("/api/v3/klines?symbol={simbolo}");
    }

    @Test
    void mascaraTokenCodificadoNaUrl() {
        assertThat(ConvencaoHttpSemSegredo.mascarar("https://api.telegram.org/bot123%3AAAabc/sendMessage"))
                .isEqualTo("https://api.telegram.org/bot***/sendMessage");
    }
}
