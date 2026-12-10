package com.example.bc_monitor.client;

import com.example.bc_monitor.config.TelegramProperties;
import com.example.bc_monitor.service.Metricas;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Envia mensagens pelo Bot API ({@code sendMessage}) em HTML.
 * O token vai na URL, e as exceções do RestClient citam a URL: por isso toda falha é
 * relançada com o token mascarado, para nunca aparecer em log.
 * <p>
 * Antes do primeiro envio o cliente confere no {@code getMe} de qual bot é o token: o bot de
 * produção só publica com {@code AMBIENTE=prd}, e em prd só ele publica. Enquanto o bot não for
 * conferido, nada é enviado.
 */
@Component
@Slf4j
public class TelegramClient {

    /** Limite do Telegram para o texto de uma mensagem. */
    public static final int LIMITE_CARACTERES = 4096;
    /** Limite do Telegram para a legenda de uma foto. */
    public static final int LIMITE_LEGENDA = 1024;

    private final RestClient restClient;
    private final TelegramProperties props;
    private final Metricas metricas;
    /** Só vira true depois de o getMe confirmar que o bot pode publicar neste ambiente. */
    private volatile boolean botConferido;

    public TelegramClient(RestClient.Builder builder, TelegramProperties props, Metricas metricas) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        // foto: o Telegram processa a imagem antes de responder
        factory.setReadTimeout(Duration.ofSeconds(30));

        this.props = props;
        this.metricas = metricas;
        this.restClient = builder
                .baseUrl(props.baseUrl())
                // corpo em memória e Content-Length declarado: o upload em chunked da foto
                // com legenda longa tinha a conexão resetada pelo Telegram
                .requestFactory(new BufferingClientHttpRequestFactory(factory))
                .build();
    }

    /**
     * Pergunta ao Telegram de qual bot é o token e recusa a combinação errada de bot e ambiente.
     * Depois da primeira conferência bem-sucedida não chama de novo.
     *
     * @throws BotDoAmbienteErradoException bot de produção fora de prd, ou outro bot em prd
     * @throws TelegramIndisponivelException não deu para perguntar agora (o próximo envio tenta de novo)
     */
    public synchronized void conferirBot() {
        if (botConferido) {
            return;
        }
        RespostaGetMe resposta = executar("getMe", () -> restClient.get()
                .uri("/bot{token}/getMe", props.botToken())
                .retrieve()
                .body(RespostaGetMe.class));
        String bot = resposta == null || resposta.result() == null ? null : resposta.result().username();
        if (bot == null || bot.isBlank()) {
            throw new TelegramRecusouException("getMe não disse o nome do bot");
        }

        boolean ehBotDeProducao = normalizar(bot).equals(normalizar(props.botProducao()));
        if (props.producao() && !ehBotDeProducao) {
            throw new BotDoAmbienteErradoException("em prd só o @" + normalizar(props.botProducao())
                    + " publica, mas TELEGRAM_BOT_TOKEN é do @" + bot);
        }
        if (!props.producao() && ehBotDeProducao) {
            throw new BotDoAmbienteErradoException("TELEGRAM_BOT_TOKEN é do bot de produção @" + bot
                    + ", mas o ambiente é " + (props.ambiente() == null ? "vazio" : props.ambiente())
                    + " (AMBIENTE=prd só em produção). Use o token do bot de dev.");
        }
        botConferido = true;
        log.info("Telegram: publicando como @{} (ambiente {})", bot, props.producao() ? "prd" : "fora de produção");
    }

    private static String normalizar(String bot) {
        String semArroba = bot.strip().startsWith("@") ? bot.strip().substring(1) : bot.strip();
        return semArroba.toLowerCase(Locale.ROOT);
    }

    public boolean ativo() {
        return props.ativo();
    }

    /**
     * Manda {@code html} para o chat configurado. O texto já deve vir com o conteúdo variável
     * escapado ({@link #escaparHtml}).
     *
     * @throws TelegramRecusouException o Telegram recusou de vez (4xx exceto 429): não adianta repetir
     * @throws TelegramIndisponivelException rede, timeout, 429 ou 5xx: vale tentar de novo
     */
    public void enviar(String html) {
        exigirAtivo();
        Map<String, Object> corpo = Map.of(
                "chat_id", props.chatId(),
                "text", limitar(html),
                "parse_mode", "HTML",
                "link_preview_options", Map.of("is_disabled", true)
        );
        executar("sendMessage", () -> restClient.post()
                .uri("/bot{token}/sendMessage", props.botToken())
                .contentType(MediaType.APPLICATION_JSON)
                .body(corpo)
                .retrieve()
                .toBodilessEntity());
    }

    /**
     * Manda uma imagem PNG com legenda curta (HTML, até {@value #LIMITE_LEGENDA} caracteres).
     * Mesmas exceções de {@link #enviar}.
     */
    public void enviarFoto(byte[] png, String legendaHtml) {
        exigirAtivo();
        MultiValueMap<String, Object> partes = new LinkedMultiValueMap<>();
        partes.add("chat_id", props.chatId());
        partes.add("caption", limitar(legendaHtml, LIMITE_LEGENDA));
        partes.add("parse_mode", "HTML");
        partes.add("photo", new ByteArrayResource(png) {
            @Override
            public String getFilename() {
                return "resumo.png";
            }
        });
        executar("sendPhoto", () -> restClient.post()
                .uri("/bot{token}/sendPhoto", props.botToken())
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(partes)
                .retrieve()
                .toBodilessEntity());
    }

    private void exigirAtivo() {
        if (!props.ativo()) {
            throw new IllegalStateException("Telegram desligado ou sem TELEGRAM_BOT_TOKEN/TELEGRAM_CHAT_ID");
        }
        conferirBot();
    }

    /** Traduz as falhas do RestClient, sempre sem o token e sem a exceção original (que cita a URL). */
    private void executar(String metodo, Runnable chamada) {
        executar(metodo, () -> {
            chamada.run();
            return null;
        });
    }

    private <T> T executar(String metodo, Supplier<T> chamada) {
        try {
            T resultado = chamada.get();
            metricas.envioTelegram(metodo, Metricas.SUCESSO);
            return resultado;
        } catch (RestClientResponseException e) {
            String detalhe = mascarar("HTTP " + e.getStatusCode().value() + ": " + e.getResponseBodyAsString());
            if (e.getStatusCode().is4xxClientError() && e.getStatusCode().value() != 429) {
                metricas.envioTelegram(metodo, Metricas.RECUSADO);
                throw new TelegramRecusouException(detalhe);
            }
            metricas.envioTelegram(metodo, Metricas.INDISPONIVEL);
            throw new TelegramIndisponivelException(detalhe);
        } catch (RestClientException e) {
            metricas.envioTelegram(metodo, Metricas.INDISPONIVEL);
            throw new TelegramIndisponivelException(mascarar(e.getMessage()));
        }
    }

    /**
     * Tamanho que o Telegram conta nos limites: o texto depois de tirar as tags e
     * desfazer as entidades ({@code <b>x</b>} conta 1, {@code &amp;} conta 1).
     */
    public static int tamanhoVisivel(String html) {
        String semTags = html.replaceAll("<[^>]+>", "");
        return semTags.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").length();
    }

    /** Escapa o que o parse_mode HTML do Telegram exige: {@code & < >}. */
    public static String escaparHtml(String texto) {
        return texto.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Corta no limite do Telegram, sem deixar uma entidade HTML ({@code &amp;}) pela metade. */
    static String limitar(String texto) {
        return limitar(texto, LIMITE_CARACTERES);
    }

    static String limitar(String texto, int limite) {
        if (texto.length() <= limite) {
            return texto;
        }
        String cortado = texto.substring(0, limite - 1);
        int ultimoE = cortado.lastIndexOf('&');
        if (ultimoE >= 0 && cortado.indexOf(';', ultimoE) < 0) {
            cortado = cortado.substring(0, ultimoE);
        }
        return cortado + "…";
    }

    private String mascarar(String mensagem) {
        if (mensagem == null) {
            return "sem detalhe";
        }
        // na URL o token aparece codificado (":" vira "%3A"): mascara o trecho /bot.../ inteiro,
        // e o token cru onde mais ele aparecer
        String mascarada = mensagem.replaceAll("/bot[^/\\s\"]+", "/bot***");
        String token = props.botToken();
        return token == null || token.isBlank() ? mascarada : mascarada.replace(token, "***");
    }

    /** Falha definitiva: token inválido, chat inexistente, bot bloqueado, HTML malformado. */
    public static class TelegramRecusouException extends RuntimeException {
        public TelegramRecusouException(String mensagem) {
            super("Telegram recusou a mensagem: " + mensagem);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RespostaGetMe(Bot result) {
        @JsonIgnoreProperties(ignoreUnknown = true)
        record Bot(String username) {
        }
    }

    /** O token é de um bot que não pode publicar neste ambiente. Nada é enviado. */
    public static class BotDoAmbienteErradoException extends IllegalStateException {
        public BotDoAmbienteErradoException(String mensagem) {
            super(mensagem);
        }
    }

    /** Falha temporária: rede, timeout, limite de envio (429) ou erro do Telegram (5xx). */
    public static class TelegramIndisponivelException extends RuntimeException {
        public TelegramIndisponivelException(String mensagem) {
            super("Telegram indisponível: " + mensagem);
        }
    }
}
