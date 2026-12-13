package com.example.bc_monitor.consumer;

import com.example.bc_monitor.config.AlertaProperties;
import com.example.bc_monitor.config.MarcoProperties;
import com.example.bc_monitor.dto.MarcoAtingido;
import com.example.bc_monitor.dto.PrecoColetado;
import com.example.bc_monitor.entity.Marco;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.producer.MarcoProducer;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.MarcoRepository;
import com.example.bc_monitor.service.Metricas;
import com.example.bc_monitor.service.RegraMarco;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Detecta quando uma moeda cruza um marco de preço (múltiplo do degrau configurado).
 *
 * <p>Consumer group próprio ({@code detector-marco}) no btc.precos. Guarda só o último preço de cada
 * moeda em memória: a primeira leitura depois da subida apenas marca a faixa atual. Antes de anunciar,
 * consulta o banco: o mesmo marco não sai de novo dentro de {@code btc.marco.repeticao-horas}, e nada
 * sai se o alerta de movimento já avisou a mesma moeda e direção na última janela.
 */
@Component
@Slf4j
public class DetectorMarco {

    private final Map<String, PrecoColetado> ultimos = new HashMap<>();

    private final MarcoProperties marcoProperties;
    private final AlertaProperties alertaProperties;
    private final MarcoRepository marcoRepository;
    private final AlertaRepository alertaRepository;
    private final MarcoProducer marcoProducer;
    private final Clock clock;
    private final Metricas metricas;

    public DetectorMarco(MarcoProperties marcoProperties, AlertaProperties alertaProperties,
                         MarcoRepository marcoRepository, AlertaRepository alertaRepository,
                         MarcoProducer marcoProducer, Clock clock, Metricas metricas) {
        this.marcoProperties = marcoProperties;
        this.alertaProperties = alertaProperties;
        this.marcoRepository = marcoRepository;
        this.alertaRepository = alertaRepository;
        this.marcoProducer = marcoProducer;
        this.clock = clock;
        this.metricas = metricas;
    }

    // latest: na primeira subida do grupo não reprocessa o histórico (marco velho não interessa)
    @KafkaListener(topics = "${btc.topicos.precos}", groupId = "detector-marco",
            properties = "auto.offset.reset=latest")
    public synchronized void analisar(PrecoColetado preco) {
        BigDecimal degrau = marcoProperties.degraus().get(preco.simbolo());
        if (degrau == null) {
            return;
        }
        PrecoColetado anterior = ultimos.get(preco.simbolo());
        if (anterior != null && !preco.coletadoEm().isAfter(anterior.coletadoEm())) {
            log.debug("leitura de {} fora de ordem ou repetida, ignorada: {}", preco.simbolo(), preco.coletadoEm());
            return;
        }
        ultimos.put(preco.simbolo(), preco);
        // sem anterior (subida), leitura atrasada ou buraco na coleta: o cruzamento, se houve,
        // aconteceu num momento que não dá para afirmar; só registra o preço
        if (anterior == null || atrasada(preco) || buraco(anterior, preco)) {
            return;
        }

        Optional<BigDecimal> cruzado = RegraMarco.cruzado(anterior.preco(), preco.preco(), degrau);
        if (cruzado.isEmpty()) {
            return;
        }
        BigDecimal valor = cruzado.get();
        Movimento direcao = preco.preco().compareTo(anterior.preco()) > 0 ? Movimento.SUBIU : Movimento.CAIU;

        Instant quando = preco.coletadoEm();
        if (marcoRepository.existsBySimboloAndValorAndDetectadoEmAfter(preco.simbolo(), valor,
                quando.minus(marcoProperties.repeticao()))) {
            log.debug("marco {} de {} já saiu nas últimas {} h", valor, preco.simbolo(), marcoProperties.repeticaoHoras());
            return;
        }
        if (alertaRepository.existsBySimboloAndDirecaoAndDetectadoEmAfter(preco.simbolo(), direcao,
                quando.minus(alertaProperties.janela()))) {
            log.debug("marco {} de {} omitido: o alerta de movimento já avisou", valor, preco.simbolo());
            return;
        }

        registrar(preco, valor, direcao);
    }

    private boolean atrasada(PrecoColetado preco) {
        Duration idade = Duration.between(preco.coletadoEm(), Instant.now(clock));
        return idade.compareTo(alertaProperties.atrasoMaximo()) > 0;
    }

    private boolean buraco(PrecoColetado anterior, PrecoColetado atual) {
        return Duration.between(anterior.coletadoEm(), atual.coletadoEm()).compareTo(alertaProperties.atrasoMaximo()) > 0;
    }

    private void registrar(PrecoColetado preco, BigDecimal valor, Movimento direcao) {
        Marco marco = marcoRepository.save(new Marco(preco.simbolo(), valor, direcao, preco.preco(), preco.coletadoEm()));
        metricas.marco(marco.getSimbolo(), marco.getDirecao());
        log.info("marco de preço: {} {} {} (agora {})", marco.getSimbolo(), marco.getDirecao(),
                marco.getValor().toPlainString(), marco.getPrecoAtual());
        marcoProducer.publicar(new MarcoAtingido(marco.getId(), marco.getSimbolo(), marco.getValor(),
                marco.getDirecao(), marco.getPrecoAtual(), marco.getDetectadoEm()));
    }
}
