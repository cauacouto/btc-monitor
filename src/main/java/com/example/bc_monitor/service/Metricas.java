package com.example.bc_monitor.service;

import com.example.bc_monitor.enums.Movimento;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Métricas de negócio num lugar só: nomes e tags ficam consistentes entre as classes e com os
 * dashboards e alertas do Grafana (observabilidade/grafana). No Prometheus os pontos viram
 * underline e contadores ganham {@code _total}: {@code btc.coletas} → {@code btc_coletas_total}.
 */
@Component
public class Metricas {

    public static final String SUCESSO = "sucesso";
    public static final String FALHA = "falha";
    public static final String VAZIA = "vazia";
    public static final String RECUSADO = "recusado";
    public static final String INDISPONIVEL = "indisponivel";
    public static final String ENVIADO = "enviado";
    public static final String SEM_DADOS = "sem_dados";

    private final MeterRegistry registry;
    /** Último preço de cada moeda; o Gauge lê daqui (e precisa de referência forte). */
    private final Map<String, AtomicReference<Double>> precos = new ConcurrentHashMap<>();
    private BooleanSupplier resumoPendente;

    public Metricas(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Rodada de coleta na Binance: sucesso, falha (exceção) ou vazia (resposta sem tickers). */
    public void coleta(String resultado) {
        registry.counter("btc.coletas", "resultado", resultado).increment();
    }

    public void preco(String simbolo, BigDecimal preco) {
        precos.computeIfAbsent(simbolo, s -> {
            AtomicReference<Double> atual = new AtomicReference<>(Double.NaN);
            Gauge.builder("btc.preco", atual, AtomicReference::get)
                    .tag("simbolo", s)
                    .description("último preço coletado, em USDT")
                    .register(registry);
            return atual;
        }).set(preco.doubleValue());
    }

    public void alerta(String simbolo, Movimento direcao) {
        registry.counter("btc.alertas", "simbolo", simbolo, "direcao", direcao.name()).increment();
    }

    /** @param metodo sendMessage ou sendPhoto */
    public void envioTelegram(String metodo, String resultado) {
        registry.counter("btc.telegram.envios", "metodo", metodo, "resultado", resultado).increment();
    }

    public void chamadaIa(String provedor, String resultado) {
        registry.counter("btc.ia.chamadas", "provedor", provedor, "resultado", resultado).increment();
    }

    /** Nenhum provedor respondeu: o resumo saiu sem análise. */
    public void iaSemResposta() {
        registry.counter("btc.ia.sem.resposta").increment();
    }

    /** Tentativa de resumo diário: enviado, sem_dados (Binance) ou falha (envio). */
    public void resumo(String resultado) {
        registry.counter("btc.resumos", "resultado", resultado).increment();
    }

    /** Marco de preço anunciado (a moeda cruzou um múltiplo do degrau). */
    public void marco(String simbolo, Movimento direcao) {
        registry.counter("btc.marcos", "simbolo", simbolo, "direcao", direcao.name()).increment();
    }

    /** Tentativa de resumo da semana: enviado, sem_dados (Binance) ou falha (envio). */
    public void semanal(String resultado) {
        registry.counter("btc.semanais", "resultado", resultado).increment();
    }

    /** Tentativa de abertura do dia: enviado, sem_dados (Binance) ou falha (envio). */
    public void abertura(String resultado) {
        registry.counter("btc.aberturas", "resultado", resultado).increment();
    }

    /** 1 enquanto o resumo do último dia fechado não foi enviado; base do alerta de resumo atrasado. */
    public void registrarResumoPendente(BooleanSupplier pendente) {
        this.resumoPendente = pendente;
        Gauge.builder("btc.resumo.pendente", this, m -> m.resumoPendenteComoNumero())
                .description("1 se o resumo do último dia fechado ainda não foi enviado")
                .register(registry);
    }

    private double resumoPendenteComoNumero() {
        try {
            return resumoPendente.getAsBoolean() ? 1 : 0;
        } catch (RuntimeException e) {
            // banco fora: sem valor em vez de um falso "pendente"
            return Double.NaN;
        }
    }
}
