package com.example.bc_monitor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Provedores de IA ({@code ia.*}), tentados na ordem da lista. Todos falam o formato
 * OpenAI Chat Completions; trocar de modelo ou de provedor é só mudar configuração.
 *
 * @param provedores      ordem de preferência; provedor sem chave é pulado
 * @param timeoutSegundos tempo máximo de resposta de cada provedor
 * @param maxTokens       teto de tokens da resposta (no gpt-oss inclui o raciocínio)
 */
@ConfigurationProperties("ia")
public record IaProperties(
        List<Provedor> provedores,
        int timeoutSegundos,
        int maxTokens
) {

    public IaProperties {
        provedores = provedores == null ? List.of() : List.copyOf(provedores);
        if (timeoutSegundos <= 0 || maxTokens <= 0) {
            throw new IllegalArgumentException("ia.timeout-segundos e ia.max-tokens precisam ser positivos");
        }
    }

    /**
     * @param nome            nome curto, vai para o log e para {@code resumo_diario.provedor}
     * @param baseUrl         até o {@code /v1}; o cliente acrescenta {@code /chat/completions}
     * @param apiKey          enviada como Bearer; vazia = provedor desligado
     * @param modelo          ID do modelo no provedor
     * @param reasoningEffort {@code low|medium|high}, enviado só se preenchido (nem todo provedor aceita)
     */
    public record Provedor(
            String nome,
            String baseUrl,
            String apiKey,
            String modelo,
            String reasoningEffort
    ) {

        public Provedor {
            if (nome == null || nome.isBlank() || baseUrl == null || baseUrl.isBlank()
                    || modelo == null || modelo.isBlank()) {
                throw new IllegalArgumentException("ia.provedores: nome, base-url e modelo são obrigatórios");
            }
        }

        public boolean temChave() {
            return apiKey != null && !apiKey.isBlank();
        }
    }
}
