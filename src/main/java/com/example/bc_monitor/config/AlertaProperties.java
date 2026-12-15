package com.example.bc_monitor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

/**
 * Regras do alerta de movimentação relevante ({@code btc.alerta.*}).
 *
 * @param janelaMinutos        janela curta: preço atual contra a mínima/máxima dos últimos N minutos
 * @param janelaMediaMinutos   janela média, só olhada quando a curta não deu nada (subida/queda lenta)
 * @param multiplicadorReforco dentro do cooldown, só alerta de novo se a variação (da janela ou acumulada
 *                             desde o alerta anterior) for N vezes a do último alerta
 * @param atrasoMaximoSegundos leitura mais velha que isso só alimenta a janela, nunca vira alerta
 * @param moedas               por símbolo, o limiar de cada janela e o cooldown ({@code btc.alerta.moedas.BTCUSDT.*})
 * @param manada               filtro do efeito manada: depois de um alerta do líder, as outras pedem mais
 */
@ConfigurationProperties("btc.alerta")
public record AlertaProperties(
        int janelaMinutos,
        int janelaMediaMinutos,
        BigDecimal multiplicadorReforco,
        int atrasoMaximoSegundos,
        Map<String, RegraMoeda> moedas,
        Manada manada
) {

    public AlertaProperties {
        if (janelaMinutos <= 0 || atrasoMaximoSegundos <= 0) {
            throw new IllegalArgumentException("btc.alerta: janela e atraso precisam ser positivos");
        }
        if (janelaMediaMinutos <= janelaMinutos) {
            throw new IllegalArgumentException("btc.alerta.janela-media-minutos precisa ser maior que a janela curta");
        }
        if (multiplicadorReforco == null || multiplicadorReforco.compareTo(BigDecimal.ONE) <= 0) {
            throw new IllegalArgumentException("btc.alerta.multiplicador-reforco precisa ser maior que 1");
        }
        if (manada == null) {
            throw new IllegalArgumentException("btc.alerta.manada.* precisa ser configurado");
        }
        if (manada.minutos() < janelaMinutos) {
            // a altcoin barrada ainda tem o topo/fundo na janela curta: alertaria quando a manada vencesse
            throw new IllegalArgumentException("btc.alerta.manada.minutos precisa ser pelo menos a janela curta");
        }
        moedas = moedas == null ? Map.of() : Map.copyOf(moedas);
        moedas.forEach((simbolo, regra) -> {
            if (regra.cooldownMinutos() < janelaMediaMinutos) {
                // vencido o cooldown, a janela média ainda veria o mesmo topo/fundo e repetiria o aviso
                throw new IllegalArgumentException("btc.alerta.moedas." + simbolo
                        + ".cooldown-minutos precisa ser pelo menos a janela média");
            }
        });
    }

    /**
     * @param limiar          variação mínima, em %, na janela curta
     * @param limiarMedio     variação mínima, em %, na janela média
     * @param cooldownMinutos tempo sem novo alerta da moeda na mesma direção (salvo reforço)
     */
    public record RegraMoeda(BigDecimal limiar, BigDecimal limiarMedio, int cooldownMinutos) {

        public RegraMoeda {
            if (limiar == null || limiar.signum() <= 0 || limiarMedio == null || limiarMedio.compareTo(limiar) <= 0) {
                throw new IllegalArgumentException("btc.alerta.moedas.*: limiar > 0 e limiar-medio maior que o limiar");
            }
            if (cooldownMinutos < 0) {
                throw new IllegalArgumentException("btc.alerta.moedas.*.cooldown-minutos não pode ser negativo");
            }
        }

        public Duration cooldown() {
            return Duration.ofMinutes(cooldownMinutos);
        }
    }

    /**
     * @param lider         símbolo que puxa o mercado (BTCUSDT)
     * @param minutos       por quanto tempo depois de um alerta do líder o filtro vale
     * @param multiplicador quantas vezes o próprio limiar a outra moeda precisa andar nesse tempo
     */
    public record Manada(String lider, int minutos, BigDecimal multiplicador) {

        public Manada {
            if (lider == null || lider.isBlank() || minutos <= 0
                    || multiplicador == null || multiplicador.compareTo(BigDecimal.ONE) < 0) {
                throw new IllegalArgumentException("btc.alerta.manada: líder, minutos > 0 e multiplicador >= 1");
            }
        }

        public Duration janela() {
            return Duration.ofMinutes(minutos);
        }
    }

    /** Regra da moeda; moeda coletada sem regra é erro de configuração. */
    public RegraMoeda regra(String simbolo) {
        RegraMoeda regra = moedas.get(simbolo);
        if (regra == null) {
            throw new IllegalArgumentException("btc.alerta.moedas." + simbolo + " não configurado");
        }
        return regra;
    }

    public Duration janela() {
        return Duration.ofMinutes(janelaMinutos);
    }

    public Duration janelaMedia() {
        return Duration.ofMinutes(janelaMediaMinutos);
    }

    public Duration atrasoMaximo() {
        return Duration.ofSeconds(atrasoMaximoSegundos);
    }
}
