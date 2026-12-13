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

/** Marco de preço anunciado: a moeda cruzou {@code valor} (múltiplo do degrau) na {@code direcao}. */
@Entity
@Table(name = "marco")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Marco {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String simbolo;

    @Column(nullable = false, precision = 20, scale = 8)
    private BigDecimal valor;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Movimento direcao;

    @Column(name = "preco_atual", nullable = false, precision = 20, scale = 8)
    private BigDecimal precoAtual;

    @Column(name = "detectado_em", nullable = false)
    private Instant detectadoEm;

    @Column(name = "notificado_em")
    private Instant notificadoEm;

    public Marco(String simbolo, BigDecimal valor, Movimento direcao, BigDecimal precoAtual, Instant detectadoEm) {
        if (direcao == Movimento.ESTAVEL) {
            throw new IllegalArgumentException("marco só existe para SUBIU ou CAIU");
        }
        this.simbolo = simbolo;
        this.valor = valor;
        this.direcao = direcao;
        this.precoAtual = precoAtual;
        this.detectadoEm = detectadoEm;
    }

    public void marcarNotificado(Instant quando) {
        this.notificadoEm = quando;
    }
}
