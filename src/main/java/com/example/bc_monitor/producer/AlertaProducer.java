package com.example.bc_monitor.producer;

import com.example.bc_monitor.dto.MovimentoRelevante;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class AlertaProducer {

    private final KafkaTemplate<String, MovimentoRelevante> kafkaTemplate;
    private final String topico;

    public AlertaProducer(KafkaTemplate<String, MovimentoRelevante> kafkaTemplate,
                          @Value("${btc.topicos.alertas}") String topico) {
        this.kafkaTemplate = kafkaTemplate;
        this.topico = topico;
    }

    public void publicar(MovimentoRelevante movimento) {
        kafkaTemplate.send(topico, movimento.simbolo(), movimento)
                .whenComplete((resultado, erro) -> {
                    if (erro == null) {
                        log.info("alerta {} {} {}% publicado na partição {} offset {}",
                                movimento.simbolo(),
                                movimento.direcao(),
                                movimento.variacaoPercentual(),
                                resultado.getRecordMetadata().partition(),
                                resultado.getRecordMetadata().offset());
                    } else {
                        log.error("falha ao publicar alerta {} de {}", movimento.alertaId(), movimento.simbolo(), erro);
                    }
                });
    }
}
