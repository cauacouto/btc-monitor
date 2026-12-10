package com.example.bc_monitor.client;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.example.bc_monitor.service.Metricas;
import com.example.bc_monitor.client.TelegramClient.TelegramIndisponivelException;
import com.example.bc_monitor.config.TelegramProperties;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TelegramClientTest {

    @Test
    void escapaOsTresCaracteresDoHtmlDoTelegram() {
        assertThat(TelegramClient.escaparHtml("a < b && c > d")).isEqualTo("a &lt; b &amp;&amp; c &gt; d");
    }

    @Test
    void tamanhoVisivelIgnoraTagsEContaEntidadeComoUmCaractere() {
        assertThat(TelegramClient.tamanhoVisivel("<b>BTC</b> &amp; <i>ETH</i> &lt;3")).isEqualTo("BTC & ETH <3".length());
    }

    @Test
    void textoNoLimiteNaoECortado() {
        String texto = "x".repeat(TelegramClient.LIMITE_CARACTERES);
        assertThat(TelegramClient.limitar(texto)).isEqualTo(texto);
    }

    @Test
    void textoLongoECortadoNoLimite() {
        String cortado = TelegramClient.limitar("x".repeat(5000));
        assertThat(cortado).hasSize(TelegramClient.LIMITE_CARACTERES).endsWith("…");
    }

    @Test
    void corteNaoDeixaEntidadeHtmlPelaMetade() {
        // "&amp;" começa 2 caracteres antes do ponto de corte
        String texto = "x".repeat(TelegramClient.LIMITE_CARACTERES - 3) + "&amp;" + "y".repeat(100);

        String cortado = TelegramClient.limitar(texto);

        assertThat(cortado).doesNotContain("&").endsWith("x…");
    }

    @Test
    void falhaDeRedeNaoVazaOTokenNaMensagem() {
        String token = "123456:SEGREDO-de-teste";
        // porta 1 recusa a conexão na hora; a exceção do RestClient cita a URL com o token
        TelegramProperties props = new TelegramProperties(true, token, "42", "http://127.0.0.1:1", 30, "dev", "Cryptooiabot");
        TelegramClient client = new TelegramClient(RestClient.builder(), props, new Metricas(new SimpleMeterRegistry()));

        assertThatThrownBy(() -> client.enviar("oi"))
                .isInstanceOf(TelegramIndisponivelException.class)
                .hasMessageContaining("bot***")
                .hasMessageNotContaining("SEGREDO")
                .hasNoCause();
    }
}
