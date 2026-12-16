package com.example.bc_monitor.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlertaPropertiesTest {

    /** Liga o btc.alerta.* do application.properties de verdade, como o Spring faz na subida. */
    private static AlertaProperties doArquivo(Properties arquivo) {
        MapConfigurationPropertySource fonte = new MapConfigurationPropertySource();
        arquivo.stringPropertyNames().stream()
                .filter(chave -> chave.startsWith("btc.alerta."))
                .forEach(chave -> fonte.put(chave, arquivo.getProperty(chave)));
        return new Binder(fonte).bind("btc.alerta", AlertaProperties.class).get();
    }

    private static Properties arquivo() throws IOException {
        return PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));
    }

    @Test
    void todaMoedaColetadaTemRegraNoArquivo() throws IOException {
        Properties arquivo = arquivo();
        AlertaProperties props = doArquivo(arquivo);

        // a chave fica maiúscula como o símbolo da Binance; se virasse minúscula, o detector não subiria
        Arrays.stream(arquivo.getProperty("btc.coleta.simbolos").split(","))
                .forEach(simbolo -> assertThat(props.moedas()).containsKey(simbolo.trim()));
    }

    @Test
    void valoresDoArquivo() throws IOException {
        AlertaProperties props = doArquivo(arquivo());

        assertThat(props.janela()).hasMinutes(60);
        assertThat(props.janelaMedia()).hasHours(4);
        assertThat(props.regra("BTCUSDT").limiar()).isEqualByComparingTo("2.0");
        assertThat(props.regra("BTCUSDT").cooldown()).hasHours(4);
        assertThat(props.regra("XRPUSDT").limiarMedio()).isEqualByComparingTo("10.0");
        assertThat(props.regra("XRPUSDT").cooldown()).hasHours(6);
        assertThat(props.manada().lider()).isEqualTo("BTCUSDT");
        assertThat(props.manada().janela()).hasMinutes(60);
        assertThat(props.manada().multiplicador()).isEqualByComparingTo("1.5");
    }

    @Test
    void moedaSemRegraEhErroComONome() {
        AlertaProperties props = new AlertaProperties(60, 240, new BigDecimal("2"), 120, Map.of(),
                new AlertaProperties.Manada("BTCUSDT", 60, new BigDecimal("1.5")));

        assertThatThrownBy(() -> props.regra("DOGEUSDT"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("btc.alerta.moedas.DOGEUSDT");
    }

    @Test
    void cooldownMenorQueAJanelaMediaRepetiriaOMesmoMovimento() {
        // a janela de 4 h ainda veria o mesmo topo depois de um cooldown de 1 h
        assertThatThrownBy(() -> new AlertaProperties(60, 240, new BigDecimal("2"), 120,
                Map.of("BTCUSDT", new AlertaProperties.RegraMoeda(new BigDecimal("2"), new BigDecimal("5"), 60)),
                new AlertaProperties.Manada("BTCUSDT", 60, new BigDecimal("1.5"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BTCUSDT");
    }

    @Test
    void manadaMaisCurtaQueAJanelaSoAtrasariaOAlerta() {
        // a altcoin barrada ainda tem o topo na janela de 1 h: com manada de 30 min ela alertaria depois
        assertThatThrownBy(() -> new AlertaProperties(60, 240, new BigDecimal("2"), 120, Map.of(),
                new AlertaProperties.Manada("BTCUSDT", 30, new BigDecimal("1.5"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void limiarMedioPrecisaSerMaiorQueOCurto() {
        assertThatThrownBy(() -> new AlertaProperties.RegraMoeda(new BigDecimal("2"), new BigDecimal("2"), 60))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
