package com.example.bc_monitor.entity;

import com.example.bc_monitor.enums.Movimento;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Movimentação relevante de uma moeda dentro da janela de tempo.
 * Só {@code notificadoEm} muda depois de criado: o resto é o fato detectado.
 */
@Entity
@Table(name = "alerta")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Alerta {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String simbolo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Movimento direcao;

    @Column(name = "preco_referencia", nullable = false, precision = 20, scale = 8)
    private BigDecimal precoReferencia;

    @Column(name = "preco_atual", nullable = false, precision = 20, scale = 8)
    private BigDecimal precoAtual;

    @Column(name = "variacao_percentual", nullable = false, precision = 10, scale = 4)
    private BigDecimal variacaoPercentual;

    @Column(name = "janela_minutos", nullable = false)
    private int janelaMinutos;

    @Column(name = "detectado_em", nullable = false)
    private Instant detectadoEm;

    @Column(name = "notificado_em")
    private Instant notificadoEm;

    /** true = "segue caindo/subindo": variação acumulada desde a referência de um alerta anterior. */
    @Column(nullable = false)
    private boolean acumulado;

    public Alerta(String simbolo, Movimento direcao, BigDecimal precoReferencia, BigDecimal precoAtual,
                  BigDecimal variacaoPercentual, int janelaMinutos, Instant detectadoEm) {
        this(simbolo, direcao, precoReferencia, precoAtual, variacaoPercentual, janelaMinutos, detectadoEm, false);
    }

    public Alerta(String simbolo, Movimento direcao, BigDecimal precoReferencia, BigDecimal precoAtual,
                  BigDecimal variacaoPercentual, int janelaMinutos, Instant detectadoEm, boolean acumulado) {
        if (direcao == Movimento.ESTAVEL) {
            throw new IllegalArgumentException("alerta só existe para SUBIU ou CAIU");
        }
        this.simbolo = simbolo;
        this.direcao = direcao;
        this.precoReferencia = precoReferencia;
        this.precoAtual = precoAtual;
        this.variacaoPercentual = variacaoPercentual;
        this.janelaMinutos = janelaMinutos;
        this.detectadoEm = detectadoEm;
        this.acumulado = acumulado;
    }

    public void marcarNotificado(Instant quando) {
        this.notificadoEm = quando;
    }
}
