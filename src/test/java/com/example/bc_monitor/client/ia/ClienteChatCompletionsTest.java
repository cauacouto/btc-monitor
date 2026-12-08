package com.example.bc_monitor.client.ia;

import com.example.bc_monitor.client.ia.ClienteChatCompletions.FalhaIaException;
import com.example.bc_monitor.config.IaProperties.Provedor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ClienteChatCompletionsTest {

    private static final Provedor GROQ =
            new Provedor("groq", "https://api.groq.com/openai/v1", "chave-teste", "openai/gpt-oss-120b", "low");
    private static final String URL = "https://api.groq.com/openai/v1/chat/completions";

    private MockRestServiceServer servidor;
    private ClienteChatCompletions cliente;

    @BeforeEach
    void preparar() {
        RestClient.Builder builder = RestClient.builder();
        servidor = MockRestServiceServer.bindTo(builder).build();
        cliente = new ClienteChatCompletions(builder.build(), 800);
    }

    @Test
    void mandaPedidoNoFormatoOpenAiELeOConteudo() {
        servidor.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer chave-teste"))
                .andExpect(jsonPath("$.model").value("openai/gpt-oss-120b"))
                .andExpect(jsonPath("$.messages[0].role").value("system"))
                .andExpect(jsonPath("$.messages[0].content").value("sistema"))
                .andExpect(jsonPath("$.messages[1].content").value("dados"))
                .andExpect(jsonPath("$.max_tokens").value(800))
                .andExpect(jsonPath("$.reasoning_effort").value("low"))
                .andRespond(withSuccess("""
                        {"id":"x","choices":[{"index":0,"finish_reason":"stop",
                          "message":{"role":"assistant","content":"  O BTC subiu 2%.  ","reasoning":"pensando..."}}],
                         "usage":{"total_tokens":120}}""", MediaType.APPLICATION_JSON));

        assertThat(cliente.completar(GROQ, "sistema", "dados")).isEqualTo("O BTC subiu 2%.");
        servidor.verify();
    }

    @Test
    void semReasoningEffortNaoMandaOCampo() {
        Provedor semEsforco = new Provedor("or", "https://or/v1", "k", "m", null);
        servidor.expect(requestTo("https://or/v1/chat/completions"))
                .andExpect(jsonPath("$.reasoning_effort").doesNotExist())
                .andRespond(withSuccess("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}", MediaType.APPLICATION_JSON));

        assertThat(cliente.completar(semEsforco, "s", "u")).isEqualTo("ok");
    }

    @Test
    void modeloDescontinuadoViraFalhaComDetalhe() {
        servidor.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"message\":\"The model `openai/gpt-oss-120b` has been decommissioned\"}}"));

        assertThatThrownBy(() -> cliente.completar(GROQ, "s", "u"))
                .isInstanceOf(FalhaIaException.class)
                .hasMessageContaining("groq")
                .hasMessageContaining("HTTP 404")
                .hasMessageContaining("decommissioned")
                .hasMessageNotContaining("chave-teste");
    }

    @Test
    void limiteDeUsoViraFalha() {
        servidor.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> cliente.completar(GROQ, "s", "u"))
                .isInstanceOf(FalhaIaException.class)
                .hasMessageContaining("HTTP 429");
    }

    @Test
    void respostaSemTextoViraFalha() {
        // gpt-oss gastou todos os tokens raciocinando e não escreveu a resposta
        servidor.expect(requestTo(URL)).andRespond(withSuccess("""
                {"choices":[{"finish_reason":"length","message":{"content":"","reasoning":"..."}}]}""",
                MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> cliente.completar(GROQ, "s", "u"))
                .isInstanceOf(FalhaIaException.class)
                .hasMessageContaining("finish_reason=length");
    }
}
