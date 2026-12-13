package com.example.bc_monitor.config;

import com.example.bc_monitor.client.TelegramClient.BotDoAmbienteErradoException;
import com.example.bc_monitor.client.TelegramClient.TelegramRecusouException;
import com.example.bc_monitor.dto.MarcoAtingido;
import com.example.bc_monitor.dto.MovimentoRelevante;
import com.example.bc_monitor.dto.PrecoColetado;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.MicrometerConsumerListener;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.util.backoff.FixedBackOff;

import java.util.HashMap;
import java.util.Map;

/**
 * Uma factory por tipo de evento. Em todas, o JSON passa pelo {@link ErrorHandlingDeserializer}:
 * uma mensagem que não desserializa vira erro tratado (log + pula) em vez de travar o consumidor
 * relendo o mesmo offset para sempre. O tipo vem da factory, não do header do produtor.
 */
@Configuration
public class ConsumerKafkaConfig {

    private final String bootstrapAddress;
    private final MeterRegistry meterRegistry;

    public ConsumerKafkaConfig(@Value("${spring.kafka.bootstrap-servers}") String bootstrapAddress,
                               MeterRegistry meterRegistry) {
        this.bootstrapAddress = bootstrapAddress;
        this.meterRegistry = meterRegistry;
    }

    @Bean
    public ConsumerFactory<String, PrecoColetado> consumerFactory() {
        return criarFactory(PrecoColetado.class, "analisador-variacao");
    }

    /** Factory padrão (precos). Falha de processamento: 2 novas tentativas rápidas e segue. */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, PrecoColetado> kafkaListenerContainerFactory(
            ConsumerFactory<String, PrecoColetado> consumerFactory) {
        ConcurrentKafkaListenerContainerFactory<String, PrecoColetado> factory = new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(new DefaultErrorHandler(new FixedBackOff(1_000L, 2)));
        factory.getContainerProperties().setObservationEnabled(true);
        return factory;
    }

    @Bean
    public ConsumerFactory<String, MovimentoRelevante> alertaConsumerFactory() {
        return criarFactory(MovimentoRelevante.class, "notificador-telegram");
    }

    /**
     * Alertas: Telegram fora do ar ou 429 → 3 novas tentativas a cada 10 s.
     * Recusa definitiva (token/chat inválido) não adianta repetir.
     */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, MovimentoRelevante> alertaListenerContainerFactory(
            ConsumerFactory<String, MovimentoRelevante> alertaConsumerFactory) {
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(new FixedBackOff(10_000L, 3));
        errorHandler.addNotRetryableExceptions(TelegramRecusouException.class, BotDoAmbienteErradoException.class);

        ConcurrentKafkaListenerContainerFactory<String, MovimentoRelevante> factory = new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(alertaConsumerFactory);
        factory.setCommonErrorHandler(errorHandler);
        factory.getContainerProperties().setObservationEnabled(true);
        return factory;
    }

    @Bean
    public ConsumerFactory<String, MarcoAtingido> marcoConsumerFactory() {
        return criarFactory(MarcoAtingido.class, "notificador-marco");
    }

    /** Marcos: mesma política dos alertas (o destino também é o Telegram). */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, MarcoAtingido> marcoListenerContainerFactory(
            ConsumerFactory<String, MarcoAtingido> marcoConsumerFactory) {
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(new FixedBackOff(10_000L, 3));
        errorHandler.addNotRetryableExceptions(TelegramRecusouException.class, BotDoAmbienteErradoException.class);

        ConcurrentKafkaListenerContainerFactory<String, MarcoAtingido> factory = new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(marcoConsumerFactory);
        factory.setCommonErrorHandler(errorHandler);
        factory.getContainerProperties().setObservationEnabled(true);
        return factory;
    }

    private <T> ConsumerFactory<String, T> criarFactory(Class<T> tipo, String grupoPadrao) {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapAddress);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, grupoPadrao);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class);
        props.put(ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS, JacksonJsonDeserializer.class);
        props.put(JacksonJsonDeserializer.VALUE_DEFAULT_TYPE, tipo.getName());
        props.put(JacksonJsonDeserializer.USE_TYPE_INFO_HEADERS, false);
        props.put(JacksonJsonDeserializer.TRUSTED_PACKAGES, "com.example.bc_monitor.dto");
        DefaultKafkaConsumerFactory<String, T> factory = new DefaultKafkaConsumerFactory<>(props);
        // métricas do próprio cliente Kafka (lag, registros consumidos) no MeterRegistry
        factory.addListener(new MicrometerConsumerListener<>(meterRegistry));
        return factory;
    }
}
