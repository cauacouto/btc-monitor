package com.example.bc_monitor.consumer;

import com.example.bc_monitor.client.BinanceClient;
import com.example.bc_monitor.config.AlertaProperties;
import com.example.bc_monitor.config.AlertaProperties.Manada;
import com.example.bc_monitor.config.AlertaProperties.RegraMoeda;
import com.example.bc_monitor.dto.BinanceKline;
import com.example.bc_monitor.dto.MovimentoRelevante;
import com.example.bc_monitor.dto.PrecoColetado;
import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.producer.AlertaProducer;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.service.Metricas;
import com.example.bc_monitor.service.RegraMovimento;
import com.example.bc_monitor.service.RegraMovimento.Avaliacao;
import com.example.bc_monitor.service.RegraMovimento.Decisao;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Detecta movimentações relevantes por moeda em duas janelas deslizantes: a curta (1 h) e, se ela
 * não deu nada, a média (4 h). Limiar e cooldown são por moeda; depois de um alerta do líder (BTC)
 * as altcoins precisam andar mais (efeito manada).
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
        this.simbolos.forEach(propriedades::regra); // moeda coletada sem regra: falha na subida, não no 1º preço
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
                List<BinanceKline> candles = binanceClient.buscarKlines(simbolo, "1m", propriedades.janelaMediaMinutos());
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

        // o deque guarda a janela média; a curta é o recorte do fim dele
        Instant inicioMedia = preco.coletadoEm().minus(propriedades.janelaMedia());
        while (!janela.isEmpty() && janela.peekFirst().coletadoEm().isBefore(inicioMedia)) {
            janela.pollFirst();
        }
        Instant inicioCurta = preco.coletadoEm().minus(propriedades.janela());
        List<BigDecimal> precosDaMedia = janela.stream().map(PrecoColetado::preco).toList();
        List<BigDecimal> precosDaCurta = janela.stream()
                .filter(leitura -> !leitura.coletadoEm().isBefore(inicioCurta))
                .map(PrecoColetado::preco)
                .toList();
        janela.addLast(preco);

        if (atrasada(preco)) {
            // backlog depois de a aplicação ficar fora: alimenta a janela, mas não avisa fato velho
            return;
        }

        RegraMoeda regra = propriedades.regra(preco.simbolo());
        candidata(precosDaCurta, precosDaMedia, preco.preco(), regra)
                .flatMap(candidata -> RegraMovimento.decidir(
                                alertaRepository.findTopBySimboloAndDirecaoOrderByDetectadoEmDesc(
                                        preco.simbolo(), candidata.avaliacao().direcao()),
                                candidata.avaliacao(),
                                preco.preco(),
                                preco.coletadoEm(),
                                regra.cooldown(),
                                propriedades.multiplicadorReforco())
                        .filter(decisao -> decisao.acumulado() || passaManada(preco, decisao, candidata.limiar()))
                        .map(decisao -> new Disparo(decisao, candidata.janelaMinutos())))
                .ifPresent(disparo -> registrar(preco, disparo));
    }

    /** Avaliação de uma das janelas, com o limiar e o tamanho dela. */
    private record Candidata(Avaliacao avaliacao, BigDecimal limiar, int janelaMinutos) { }

    /** O que vai virar alerta e em qual janela foi visto. */
    private record Disparo(Decisao decisao, int janelaMinutos) { }

    /** A janela curta primeiro; a média só se a curta não deu nada (pega o movimento lento). */
    private Optional<Candidata> candidata(List<BigDecimal> curta, List<BigDecimal> media, BigDecimal atual,
                                          RegraMoeda regra) {
        Optional<Candidata> pelaCurta = RegraMovimento.avaliar(curta, atual, regra.limiar())
                .map(avaliacao -> new Candidata(avaliacao, regra.limiar(), propriedades.janelaMinutos()));
        if (pelaCurta.isPresent()) {
            return pelaCurta;
        }
        return RegraMovimento.avaliar(media, atual, regra.limiarMedio())
                .map(avaliacao -> new Candidata(avaliacao, regra.limiarMedio(), propriedades.janelaMediaMinutos()));
    }

    /**
     * Efeito manada: o líder alertou na mesma direção há pouco, ou está andando nessa direção agora?
     * Então a altcoin precisa andar mais. O "andando agora" cobre a corrida entre partições: na mesma
     * coleta, a leitura da altcoin pode chegar antes de o alerta do líder estar gravado.
     */
    private boolean passaManada(PrecoColetado preco, Decisao decisao, BigDecimal limiar) {
        Manada manada = propriedades.manada();
        if (manada.lider().equals(preco.simbolo())) {
            return true;
        }
        boolean liderAlertou = liderEmMovimento(decisao.direcao(), preco.coletadoEm())
                || alertaRepository.existsBySimboloAndDirecaoAndDetectadoEmAfter(
                        manada.lider(), decisao.direcao(), preco.coletadoEm().minus(manada.janela()));
        boolean passa = RegraMovimento.passaManada(decisao.variacaoPercentual(), limiar, liderAlertou,
                manada.multiplicador());
        if (!passa) {
            log.info("{} {} {}% não alertado: acompanha o alerta de {} (efeito manada)",
                    preco.simbolo(), decisao.direcao(), decisao.variacaoPercentual(), manada.lider());
        }
        return passa;
    }

    /** O líder anda, na janela curta, pelo menos o limiar dele ÷ multiplicador da manada nessa direção? */
    private boolean liderEmMovimento(Movimento direcao, Instant quando) {
        Manada manada = propriedades.manada();
        Deque<PrecoColetado> janelaLider = janelas.get(manada.lider());
        if (janelaLider == null || janelaLider.isEmpty()) {
            return false;
        }
        PrecoColetado ultimo = janelaLider.peekLast();
        if (Duration.between(ultimo.coletadoEm(), quando).abs().compareTo(propriedades.atrasoMaximo()) > 0) {
            return false; // líder sem leitura recente: não dá para dizer que anda junto
        }
        Instant inicio = ultimo.coletadoEm().minus(propriedades.janela());
        List<BigDecimal> anteriores = janelaLider.stream()
                .filter(leitura -> leitura != ultimo && !leitura.coletadoEm().isBefore(inicio))
                .map(PrecoColetado::preco)
                .toList();
        BigDecimal limiar = propriedades.regra(manada.lider()).limiar()
                .divide(manada.multiplicador(), 4, RoundingMode.HALF_UP);
        return RegraMovimento.avaliar(anteriores, ultimo.preco(), limiar)
                .filter(avaliacao -> avaliacao.direcao() == direcao)
                .isPresent();
    }

    private boolean atrasada(PrecoColetado preco) {
        Duration idade = Duration.between(preco.coletadoEm(), Instant.now(clock));
        return idade.compareTo(propriedades.atrasoMaximo()) > 0;
    }

    private void registrar(PrecoColetado preco, Disparo disparo) {
        Decisao avaliacao = disparo.decisao();
        Alerta alerta = alertaRepository.save(new Alerta(
                preco.simbolo(),
                avaliacao.direcao(),
                avaliacao.precoReferencia(),
                preco.preco(),
                avaliacao.variacaoPercentual(),
                disparo.janelaMinutos(),
                preco.coletadoEm(),
                avaliacao.acumulado()
        ));

        metricas.alerta(alerta.getSimbolo(), alerta.getDirecao());
        log.info("movimento relevante: {} {} {}% {} (ref {} → {})",
                alerta.getSimbolo(), alerta.getDirecao(), alerta.getVariacaoPercentual(),
                alerta.isAcumulado() ? "acumulado" : "em " + alerta.getJanelaMinutos() + " min",
                alerta.getPrecoReferencia(), alerta.getPrecoAtual());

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
