package com.example.bc_monitor.client.ia;

import com.example.bc_monitor.config.IaProperties;
import com.example.bc_monitor.config.IaProperties.Provedor;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cliente único para qualquer provedor no formato OpenAI ({@code POST {base-url}/chat/completions}).
 * Lê só {@code choices[0].message.content}: o raciocínio do gpt-oss, quando vem em campo
 * separado, é ignorado.
 */
@Component
public class ClienteChatCompletions implements ClienteChat {

    /** Corpo de erro do provedor entra no log só até aqui. */
    private static final int LIMITE_DETALHE = 300;

    private final RestClient restClient;
    private final int maxTokens;

    @Autowired
    public ClienteChatCompletions(RestClient.Builder builder, IaProperties props) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(props.timeoutSegundos()));
        this.restClient = builder.requestFactory(factory).build();
        this.maxTokens = props.maxTokens();
    }

    /** Para teste: recebe o RestClient já ligado a um servidor falso. */
    ClienteChatCompletions(RestClient restClient, int maxTokens) {
        this.restClient = restClient;
        this.maxTokens = maxTokens;
    }

    @Override
    public String completar(Provedor provedor, String sistema, String usuario) {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("model", provedor.modelo());
        corpo.put("messages", List.of(
                Map.of("role", "system", "content", sistema),
                Map.of("role", "user", "content", usuario)));
        corpo.put("max_tokens", maxTokens);
        corpo.put("temperature", 0.3);
        if (provedor.reasoningEffort() != null && !provedor.reasoningEffort().isBlank()) {
            corpo.put("reasoning_effort", provedor.reasoningEffort());
        }

        Resposta resposta;
        try {
            resposta = restClient.post()
                    .uri(provedor.baseUrl() + "/chat/completions")
                    .header("Authorization", "Bearer " + provedor.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(corpo)
                    .retrieve()
                    .body(Resposta.class);
        } catch (RestClientResponseException e) {
            throw new FalhaIaException(provedor, "HTTP " + e.getStatusCode().value() + ": " + resumir(e.getResponseBodyAsString()));
        } catch (RestClientException e) {
            throw new FalhaIaException(provedor, e.getClass().getSimpleName() + ": " + e.getMessage());
        }

        String texto = extrairTexto(resposta);
        if (texto == null || texto.isBlank()) {
            String motivo = resposta != null && resposta.choices() != null && !resposta.choices().isEmpty()
                    ? resposta.choices().getFirst().finishReason()
                    : "sem choices";
            throw new FalhaIaException(provedor, "resposta sem texto (finish_reason=" + motivo + ")");
        }
        return texto.strip();
    }

    private static String extrairTexto(Resposta resposta) {
        if (resposta == null || resposta.choices() == null || resposta.choices().isEmpty()) {
            return null;
        }
        Mensagem mensagem = resposta.choices().getFirst().message();
        return mensagem == null ? null : mensagem.content();
    }

    private static String resumir(String corpo) {
        if (corpo == null) {
            return "";
        }
        String linha = corpo.replaceAll("\\s+", " ").strip();
        return linha.length() <= LIMITE_DETALHE ? linha : linha.substring(0, LIMITE_DETALHE) + "…";
    }

    /** Só os campos usados da resposta; o resto do JSON é ignorado. */
    record Resposta(List<Escolha> choices) { }

    record Escolha(Mensagem message, @JsonProperty("finish_reason") String finishReason) { }

    record Mensagem(String content) { }

    /** Falha de um provedor: o roteador registra e tenta o próximo. */
    public static class FalhaIaException extends RuntimeException {
        public FalhaIaException(Provedor provedor, String detalhe) {
            super(provedor.nome() + " (" + provedor.modelo() + "): " + detalhe);
        }
    }
}
