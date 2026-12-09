package com.example.bc_monitor.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.example.bc_monitor.client.ia.ClienteChat;
import com.example.bc_monitor.config.IaProperties;
import com.example.bc_monitor.config.IaProperties.Provedor;
import com.example.bc_monitor.dto.RespostaIA;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RoteadorIATest {

    private static final Provedor GROQ = new Provedor("groq", "https://groq", "k1", "gpt-oss-120b", "low");
    private static final Provedor CLOUDFLARE = new Provedor("cloudflare", "https://cf", "k2", "@cf/gpt-oss-120b", null);
    private static final Provedor OPENROUTER = new Provedor("openrouter", "https://or", "k3", "gpt-oss-20b:free", null);

    /** Cliente falso: responde ou falha conforme o provedor, e anota quem foi chamado. */
    private static final class ClienteFalso implements ClienteChat {
        private final Map<String, String> respostas;
        private final List<String> chamados = new ArrayList<>();

        ClienteFalso(Map<String, String> respostas) {
            this.respostas = respostas;
        }

        @Override
        public String completar(Provedor provedor, String sistema, String usuario) {
            chamados.add(provedor.nome());
            String resposta = respostas.get(provedor.nome());
            if (resposta == null) {
                throw new IllegalStateException("HTTP 404: model not found");
            }
            return resposta;
        }
    }

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private RoteadorIA roteador(ClienteChat cliente, Provedor... provedores) {
        return new RoteadorIA(cliente, new IaProperties(List.of(provedores), 30, 1000), new Metricas(registry));
    }

    private double chamadas(String provedor, String resultado) {
        return registry.counter("btc.ia.chamadas", "provedor", provedor, "resultado", resultado).count();
    }

    @Test
    void usaOPrimeiroQueResponde() {
        ClienteFalso cliente = new ClienteFalso(Map.of("groq", "resumo do groq", "cloudflare", "resumo do cf"));

        assertThat(roteador(cliente, GROQ, CLOUDFLARE, OPENROUTER).gerar("s", "u"))
                .contains(new RespostaIA("groq", "gpt-oss-120b", "resumo do groq"));
        assertThat(cliente.chamados).containsExactly("groq");
    }

    @Test
    void primeiroFalhaESegundoResponde() {
        ClienteFalso cliente = new ClienteFalso(Map.of("cloudflare", "resumo do cf"));

        assertThat(roteador(cliente, GROQ, CLOUDFLARE, OPENROUTER).gerar("s", "u"))
                .contains(new RespostaIA("cloudflare", "@cf/gpt-oss-120b", "resumo do cf"));
        assertThat(cliente.chamados).containsExactly("groq", "cloudflare");
        assertThat(chamadas("groq", Metricas.FALHA)).isEqualTo(1);
        assertThat(chamadas("cloudflare", Metricas.SUCESSO)).isEqualTo(1);
    }

    @Test
    void todosFalhamDevolveVazio() {
        ClienteFalso cliente = new ClienteFalso(Map.of());

        assertThat(roteador(cliente, GROQ, CLOUDFLARE, OPENROUTER).gerar("s", "u")).isEmpty();
        assertThat(cliente.chamados).containsExactly("groq", "cloudflare", "openrouter");
        assertThat(registry.counter("btc.ia.sem.resposta").count()).isEqualTo(1);
    }

    @Test
    void provedorSemChaveEPulado() {
        Provedor groqSemChave = new Provedor("groq", "https://groq", " ", "gpt-oss-120b", "low");
        ClienteFalso cliente = new ClienteFalso(Map.of("groq", "não devia", "openrouter", "resumo do or"));

        assertThat(roteador(cliente, groqSemChave, OPENROUTER).gerar("s", "u"))
                .hasValueSatisfying(r -> assertThat(r.provedor()).isEqualTo("openrouter"));
        assertThat(cliente.chamados).containsExactly("openrouter");
    }

    @Test
    void semProvedoresDevolveVazio() {
        assertThat(roteador(new ClienteFalso(Map.of())).gerar("s", "u")).isEmpty();
    }
}
