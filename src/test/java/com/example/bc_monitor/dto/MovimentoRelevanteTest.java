package com.example.bc_monitor.dto;

import com.example.bc_monitor.enums.Movimento;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MovimentoRelevanteTest {

    @Test
    void eventoDaVersaoAntigaSemOCampoAcumuladoChegaComoFalse() {
        // alerta publicado antes do deploy e ainda no tópico: o JSON não tem "acumulado"
        MovimentoRelevante novo = new MovimentoRelevante(1L, "BTCUSDT", Movimento.CAIU, new BigDecimal("100"),
                new BigDecimal("98"), new BigDecimal("-2.0000"), 60, Instant.parse("2026-12-15T18:00:00Z"), true);
        String json;
        try (JacksonJsonSerializer<MovimentoRelevante> serializador = new JacksonJsonSerializer<>()) {
            json = new String(serializador.serialize("btc.alertas", novo), StandardCharsets.UTF_8);
        }
        String antigo = json.replace(",\"acumulado\":true", "").replace("\"acumulado\":true,", "");
        assertThat(antigo).doesNotContain("acumulado");

        // mesma configuração do ConsumerKafkaConfig
        try (JacksonJsonDeserializer<MovimentoRelevante> leitor = new JacksonJsonDeserializer<>()) {
            leitor.configure(Map.of(
                    JacksonJsonDeserializer.VALUE_DEFAULT_TYPE, MovimentoRelevante.class.getName(),
                    JacksonJsonDeserializer.USE_TYPE_INFO_HEADERS, false,
                    JacksonJsonDeserializer.TRUSTED_PACKAGES, "com.example.bc_monitor.dto"), false);

            MovimentoRelevante lido = leitor.deserialize("btc.alertas", antigo.getBytes(StandardCharsets.UTF_8));

            assertThat(lido.acumulado()).isFalse();
            assertThat(lido.variacaoPercentual()).isEqualByComparingTo("-2");
            assertThat(leitor.deserialize("btc.alertas", json.getBytes(StandardCharsets.UTF_8)).acumulado()).isTrue();
        }
    }
}
