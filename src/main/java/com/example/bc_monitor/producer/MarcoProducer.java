package com.example.bc_monitor.producer;

import com.example.bc_monitor.dto.MarcoAtingido;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class MarcoProducer {

    private final KafkaTemplate<String, MarcoAtingido> kafkaTemplate;
    private final String topico;

    public MarcoProducer(KafkaTemplate<String, MarcoAtingido> kafkaTemplate,
                         @Value("${btc.topicos.marcos}") String topico) {
        this.kafkaTemplate = kafkaTemplate;
        this.topico = topico;
    }

    public void publicar(MarcoAtingido marco) {
        kafkaTemplate.send(topico, marco.simbolo(), marco)
                .whenComplete((resultado, erro) -> {
                    if (erro == null) {
                        log.info("marco {} {} {} publicado na partição {} offset {}",
                                marco.simbolo(),
                                marco.direcao(),
                                marco.valor().toPlainString(),
                                resultado.getRecordMetadata().partition(),
                                resultado.getRecordMetadata().offset());
                    } else {
                        log.error("falha ao publicar marco {} de {}", marco.marcoId(), marco.simbolo(), erro);
                    }
                });
    }
}
