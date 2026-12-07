package com.example.bc_monitor.client.ia;

import com.example.bc_monitor.config.IaProperties.Provedor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Chama os provedores de verdade para conferir chave, modelo e formato da resposta.
 * Fica fora do {@code mvn test} (sufixo IT) e cada caso só roda com a chave no ambiente:
 * <pre>
 * set -a; . ./.env; set +a; ./mvnw test -Dtest=ProvedoresIaManualIT
 * </pre>
 */
class ProvedoresIaManualIT {

    private static final String SISTEMA = "Responda em português, em uma frase curta, sem markdown.";
    private static final String USUARIO = "Diga apenas: conexão funcionando.";

    private final ClienteChatCompletions cliente = new ClienteChatCompletions(restClient(), 1000);

    private static RestClient restClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(60));
        return RestClient.builder().requestFactory(factory).build();
    }

    private static String env(String nome, String padrao) {
        String valor = System.getenv(nome);
        return valor == null || valor.isBlank() ? padrao : valor;
    }

    private void conferir(Provedor provedor) {
        String texto = cliente.completar(provedor, SISTEMA, USUARIO);
        System.out.printf("%s (%s): %s%n", provedor.nome(), provedor.modelo(), texto);
        assertThat(texto).isNotBlank();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "GROQ_API_KEY", matches = ".+")
    void groq() {
        conferir(new Provedor("groq", "https://api.groq.com/openai/v1", System.getenv("GROQ_API_KEY"),
                env("GROQ_MODELO", "openai/gpt-oss-120b"), "low"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CLOUDFLARE_API_TOKEN", matches = ".+")
    void cloudflare() {
        conferir(new Provedor("cloudflare",
                "https://api.cloudflare.com/client/v4/accounts/" + System.getenv("CLOUDFLARE_ACCOUNT_ID") + "/ai/v1",
                System.getenv("CLOUDFLARE_API_TOKEN"), env("CLOUDFLARE_MODELO", "@cf/openai/gpt-oss-120b"), null));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OPENROUTER_API_KEY", matches = ".+")
    void openrouter() {
        conferir(new Provedor("openrouter", "https://openrouter.ai/api/v1", System.getenv("OPENROUTER_API_KEY"),
                env("OPENROUTER_MODELO", "openai/gpt-oss-20b"), null));
    }
}
