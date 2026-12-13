package com.example.bc_monitor.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MarcoPropertiesTest {

    @Test
    void degrausMantemOSimboloComoNoArquivo() {
        // o detector procura o degrau pelo símbolo da Binance (BTCUSDT): se a chave virasse
        // minúscula no binding, nenhum marco sairia e nada avisaria
        MapConfigurationPropertySource fonte = new MapConfigurationPropertySource(Map.of(
                "btc.marco.degraus.BTCUSDT", "1000",
                "btc.marco.degraus.XRPUSDT", "0.05",
                "btc.marco.repeticao-horas", "24"));

        MarcoProperties props = new Binder(fonte).bind("btc.marco", MarcoProperties.class).get();

        assertThat(props.degraus()).containsOnlyKeys("BTCUSDT", "XRPUSDT");
        assertThat(props.degraus().get("XRPUSDT")).isEqualByComparingTo("0.05");
        assertThat(props.repeticao()).hasHours(24);
    }
}
