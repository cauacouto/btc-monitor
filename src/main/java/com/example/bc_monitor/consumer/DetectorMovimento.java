package com.example.bc_monitor.consumer;

import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.config.AlertaProperties;
import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.MovimentoRelevante;
import com.example.bc_monitor.dto.PrecoColetado;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.producer.AlertaProducer;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.service.Metricas;
import com.example.bc_monitor.service.RegraMovimento;
import com.example.bc_monitor.service.RegraMovimento.Decisao;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Detecta movimentações relevantes numa janela deslizante por moeda.
 *
 * <p>Consumer group próprio ({@code detector-movimento}): lê o mesmo btc.precos que o
 * AnalisadorVariacao, sem disputar mensagens com ele. A janela fica em memória e é
 * pré-carregada com candles de 1 minuto da Binance na subida, para o detector não
 * passar a primeira hora cego depois de um restart.
 */
@Component
@Slf4j
public class DetectorMovimento {

    private final Map<String, Deque<PrecoColetado>> janelas = new HashMap<>();

    private final AlertaProperties propriedades;
    private final AlertaRepository alertaRepository;
    private final AlertaProducer alertaProducer;
    private final BinanceClient binanceClient;
    private final Clock clock;
    private final List<String> simbolos;
    private final Metricas metricas;

    public DetectorMovimento(AlertaProperties propriedades, AlertaRepository alertaRepository,
                             AlertaProducer alertaProducer, BinanceClient binanceClient, Clock clock,
                             @Value("${btc.coleta.simbolos}") List<String> simbolos, Metricas metricas) {
        this.propriedades = propriedades;
        this.alertaRepository = alertaRepository;
        this.alertaProducer = alertaProducer;
        this.binanceClient = binanceClient;
        this.clock = clock;
        this.simbolos = List.copyOf(simbolos);
        this.metricas = metricas;
    }

    /**
     * Roda antes de os listeners do Kafka começarem a consumir (eles sobem depois de todos os beans),
     * então a janela já está em ordem cronológica quando chega a primeira leitura ao vivo.
     */
    @PostConstruct
    void aquecerJanelas() {
        Instant agora = Instant.now(clock);
        for (String simbolo : simbolos) {
            try {
                List<BinanceKline> candles = binanceClient.buscarKlines(simbolo, "1m", propriedades.janelaMinutos());
                Deque<PrecoColetado> janela = janelas.computeIfAbsent(simbolo, s -> new ArrayDeque<>());
                candles.stream()
                        .filter(candle -> candle.fechadoEm().isBefore(agora)) // o último candle ainda está aberto
                        .map(candle -> new PrecoColetado(simbolo, candle.fechamento(), null, candle.fechadoEm(), null))
                        .forEach(janela::addLast);
                log.info("janela de {} aquecida com {} candles de 1 min", simbolo, janela.size());
            } catch (RestClientException e) {
                log.warn("não deu para aquecer a janela de {}: {}. Ela enche com as leituras ao vivo", simbolo, e.getMessage());
            }
        }
    }

    // latest: na primeira subida do grupo não reprocessa o histórico inteiro (a janela vem do aquecimento)
    @KafkaListener(topics = "${btc.topicos.precos}", groupId = "detector-movimento",
            properties = "auto.offset.reset=latest")
    public synchronized void analisar(PrecoColetado preco) {
        Deque<PrecoColetado> janela = janelas.computeIfAbsent(preco.simbolo(), s -> new ArrayDeque<>());

        if (!janela.isEmpty() && !preco.coletadoEm().isAfter(janela.peekLast().coletadoEm())) {
            log.debug("leitura de {} fora de ordem ou repetida, ignorada: {}", preco.simbolo(), preco.coletadoEm());
            return;
        }

        Instant inicioJanela = preco.coletadoEm().minus(propriedades.janela());
        while (!janela.isEmpty() && janela.peekFirst().coletadoEm().isBefore(inicioJanela)) {
            janela.pollFirst();
        }

        List<BigDecimal> precosDaJanela = janela.stream().map(PrecoColetado::preco).toList();
        janela.addLast(preco);

        if (atrasada(preco)) {
            // backlog depois de a aplicação ficar fora: alimenta a janela, mas não avisa fato velho
            return;
        }

        RegraMovimento.avaliar(precosDaJanela, preco.preco(), propriedades.limiarPercentual())
                .flatMap(avaliacao -> RegraMovimento.decidir(
                        alertaRepository.findTopBySimboloAndDirecaoOrderByDetectadoEmDesc(preco.simbolo(), avaliacao.direcao()),
                        avaliacao,
                        preco.preco(),
                        preco.coletadoEm(),
                        propriedades.cooldown(),
                        propriedades.multiplicadorReforco()))
                .ifPresent(decisao -> registrar(preco, decisao));
    }

    private boolean atrasada(PrecoColetado preco) {
        Duration idade = Duration.between(preco.coletadoEm(), Instant.now(clock));
        return idade.compareTo(propriedades.atrasoMaximo()) > 0;
    }

    private void registrar(PrecoColetado preco, Decisao avaliacao) {
        Alerta alerta = alertaRepository.save(new Alerta(
                preco.simbolo(),
                avaliacao.direcao(),
                avaliacao.precoReferencia(),
                preco.preco(),
                avaliacao.variacaoPercentual(),
                propriedades.janelaMinutos(),
                preco.coletadoEm(),
                avaliacao.acumulado()
        ));

        metricas.alerta(alerta.getSimbolo(), alerta.getDirecao());
        log.info("movimento relevante: {} {} {}% em {} min (ref {} → {})",
                alerta.getSimbolo(), alerta.getDirecao(), alerta.getVariacaoPercentual(),
                alerta.getJanelaMinutos(), alerta.getPrecoReferencia(), alerta.getPrecoAtual());

        alertaProducer.publicar(new MovimentoRelevante(
                alerta.getId(),
                alerta.getSimbolo(),
                alerta.getDirecao(),
                alerta.getPrecoReferencia(),
                alerta.getPrecoAtual(),
                alerta.getVariacaoPercentual(),
                alerta.getJanelaMinutos(),
                alerta.getDetectadoEm(),
                alerta.isAcumulado()
        ));
    }
}
