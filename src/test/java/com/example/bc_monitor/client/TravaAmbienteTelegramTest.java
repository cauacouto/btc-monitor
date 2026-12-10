package com.example.bc_monitor.client;

import com.example.bc_monitor.client.TelegramClient.BotDoAmbienteErradoException;
import com.example.bc_monitor.client.TelegramClient.TelegramIndisponivelException;
import com.example.bc_monitor.config.TelegramProperties;
import com.example.bc_monitor.config.TravaAmbienteTelegram;
import com.example.bc_monitor.service.Metricas;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * O bot de produção só publica com AMBIENTE=prd, e em prd só o bot de produção publica.
 * Servidor HTTP falso no lugar do Telegram: responde o getMe com {@link #botDoToken} e
 * anota todo envio, para provar que nada sai quando a trava recusa.
 */
class TravaAmbienteTelegramTest {

    private static final String BOT_PRODUCAO = "Cryptooiabot";

    private HttpServer servidor;
    private volatile String botDoToken;
    private final List<String> envios = new CopyOnWriteArrayList<>();

    @BeforeEach
    void subirTelegramFalso() throws IOException {
        servidor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        servidor.createContext("/", troca -> {
            String caminho = troca.getRequestURI().getPath();
            String resposta;
            if (caminho.endsWith("/getMe")) {
                resposta = "{\"ok\":true,\"result\":{\"id\":1,\"is_bot\":true,\"username\":\"" + botDoToken + "\"}}";
            } else {
                envios.add(caminho);
                resposta = "{\"ok\":true,\"result\":{}}";
            }
            byte[] corpo = resposta.getBytes(StandardCharsets.UTF_8);
            troca.getResponseHeaders().add("Content-Type", "application/json");
            troca.sendResponseHeaders(200, corpo.length);
            try (OutputStream saida = troca.getResponseBody()) {
                saida.write(corpo);
            }
        });
        servidor.start();
    }

    @AfterEach
    void derrubar() {
        servidor.stop(0);
    }

    private TelegramClient cliente(String ambiente) {
        return cliente(ambiente, "http://127.0.0.1:" + servidor.getAddress().getPort(), BOT_PRODUCAO);
    }

    private static TelegramClient cliente(String ambiente, String baseUrl, String botProducao) {
        TelegramProperties props = new TelegramProperties(true, "123:token", "@canal", baseUrl, 30, ambiente, botProducao);
        return new TelegramClient(RestClient.builder(), props, new Metricas(new SimpleMeterRegistry()));
    }

    @Test
    void devComTokenDoBotDeProducaoDerrubaASubida() {
        botDoToken = BOT_PRODUCAO;
        TelegramClient telegram = cliente("dev");

        assertThatThrownBy(() -> new TravaAmbienteTelegram(telegram).afterSingletonsInstantiated())
                .isInstanceOf(BotDoAmbienteErradoException.class)
                .hasMessageContaining("@" + BOT_PRODUCAO)
                .hasMessageContaining("dev");
        assertThat(envios).isEmpty();
    }

    @Test
    void devComTokenDoBotDeProducaoNaoEnviaNemSemPassarPelaTrava() {
        botDoToken = BOT_PRODUCAO;
        TelegramClient telegram = cliente("dev");

        assertThatThrownBy(() -> telegram.enviar("oi")).isInstanceOf(BotDoAmbienteErradoException.class);
        assertThatThrownBy(() -> telegram.enviarFoto(new byte[]{1}, "oi")).isInstanceOf(BotDoAmbienteErradoException.class);
        assertThat(envios).isEmpty();
    }

    @Test
    void ambienteSemValorContaComoDev() {
        botDoToken = BOT_PRODUCAO;
        TelegramClient telegram = cliente(null);

        assertThatThrownBy(() -> telegram.enviar("oi")).isInstanceOf(BotDoAmbienteErradoException.class);
        assertThat(envios).isEmpty();
    }

    @Test
    void comparacaoDoNomeIgnoraMaiusculasEArroba() {
        botDoToken = "cryptooiabot";
        TelegramClient telegram = cliente("dev", "http://127.0.0.1:" + servidor.getAddress().getPort(), "@CryptooiaBot");

        assertThatThrownBy(() -> telegram.enviar("oi")).isInstanceOf(BotDoAmbienteErradoException.class);
        assertThat(envios).isEmpty();
    }

    @Test
    void devComBotDeDevEnvia() {
        botDoToken = "btcmonitor_dev_bot";
        TelegramClient telegram = cliente("dev");

        new TravaAmbienteTelegram(telegram).afterSingletonsInstantiated();
        telegram.enviar("oi");

        assertThat(envios).containsExactly("/bot123:token/sendMessage");
    }

    @Test
    void prdComOutroBotDerrubaASubida() {
        botDoToken = "btcmonitor_dev_bot";
        TelegramClient telegram = cliente("prd");

        assertThatThrownBy(() -> new TravaAmbienteTelegram(telegram).afterSingletonsInstantiated())
                .isInstanceOf(BotDoAmbienteErradoException.class)
                .hasMessageContaining("@btcmonitor_dev_bot");
        assertThatThrownBy(() -> telegram.enviar("oi")).isInstanceOf(BotDoAmbienteErradoException.class);
        assertThat(envios).isEmpty();
    }

    @Test
    void prdComBotDeProducaoEnvia() {
        botDoToken = BOT_PRODUCAO;
        TelegramClient telegram = cliente("prd");

        new TravaAmbienteTelegram(telegram).afterSingletonsInstantiated();
        telegram.enviar("oi");

        assertThat(envios).containsExactly("/bot123:token/sendMessage");
    }

    @Test
    void telegramForaDoArNaSubidaNaoDerrubaAAppMasTambemNaoEnvia() {
        // porta 1 recusa a conexão: não dá para conferir o bot agora
        TelegramClient telegram = cliente("dev", "http://127.0.0.1:1", BOT_PRODUCAO);

        assertThatCode(() -> new TravaAmbienteTelegram(telegram).afterSingletonsInstantiated()).doesNotThrowAnyException();
        assertThatThrownBy(() -> telegram.enviar("oi")).isInstanceOf(TelegramIndisponivelException.class);
    }

    @Test
    void telegramDesligadoNaoConfereNada() {
        TelegramProperties props = new TelegramProperties(false, "", "", "http://127.0.0.1:1", 30, "dev", BOT_PRODUCAO);
        TelegramClient telegram = new TelegramClient(RestClient.builder(), props, new Metricas(new SimpleMeterRegistry()));

        assertThatCode(() -> new TravaAmbienteTelegram(telegram).afterSingletonsInstantiated()).doesNotThrowAnyException();
    }

    @Test
    void botDeProducaoEObrigatorioNaConfiguracao() {
        assertThatThrownBy(() -> new TelegramProperties(true, "t", "c", "https://x", 30, "dev", " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("telegram.bot-producao");
    }
}
