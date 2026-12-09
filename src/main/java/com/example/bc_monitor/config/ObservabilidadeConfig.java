package com.example.bc_monitor.config;

import io.micrometer.common.KeyValue;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.client.observation.ClientRequestObservationConvention;
import org.springframework.http.client.observation.DefaultClientRequestObservationConvention;

import java.util.regex.Pattern;

/**
 * Peças da observabilidade que o Spring Boot não liga sozinho.
 */
@Configuration
public class ObservabilidadeConfig {

    /**
     * O appender do logback-spring.xml só exporta depois de ligado ao SDK do OpenTelemetry
     * (o Boot cria o SDK, mas não instala o appender).
     */
    @Bean
    public InitializingBean instalarAppenderOpenTelemetry(OpenTelemetry openTelemetry) {
        return () -> OpenTelemetryAppender.install(openTelemetry);
    }

    /** Usada pelo RestClient.Builder do Boot em todas as chamadas HTTP de saída. */
    @Bean
    public ClientRequestObservationConvention convencaoHttpSemSegredo() {
        return new ConvencaoHttpSemSegredo();
    }

    /**
     * O token do Telegram vai na URL ({@code /bot<token>/sendMessage}) e a convenção padrão grava
     * a URL completa no span ({@code http.url}): sem isto, o token iria parar no Jaeger.
     */
    static class ConvencaoHttpSemSegredo extends DefaultClientRequestObservationConvention {

        private static final Pattern TOKEN_NA_URL = Pattern.compile("/bot[^/?\\s]+");

        static String mascarar(String valor) {
            return valor == null ? null : TOKEN_NA_URL.matcher(valor).replaceAll("/bot***");
        }

        @Override
        protected KeyValue uri(ClientRequestObservationContext context) {
            KeyValue original = super.uri(context);
            return KeyValue.of(original.getKey(), mascarar(original.getValue()));
        }

        @Override
        protected KeyValue requestUri(ClientRequestObservationContext context) {
            KeyValue original = super.requestUri(context);
            return KeyValue.of(original.getKey(), mascarar(original.getValue()));
        }
    }
}
