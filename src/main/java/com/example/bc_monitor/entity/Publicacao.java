package com.example.bc_monitor.entity;

import com.example.bc_monitor.enums.TipoPublicacao;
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

import java.time.Instant;
import java.time.LocalDate;

/**
 * Mensagem agendada que já saiu no canal. {@code provedor} e {@code modelo} ficam nulos
 * quando nenhuma IA respondeu.
 */
@Entity
@Table(name = "publicacao")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Publicacao {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TipoPublicacao tipo;

    @Column(nullable = false)
    private LocalDate referencia;

    @Column(nullable = false, columnDefinition = "text")
    private String texto;

    @Column(length = 50)
    private String provedor;

    @Column(length = 100)
    private String modelo;

    @Column(name = "enviado_em", nullable = false)
    private Instant enviadoEm;

    public Publicacao(TipoPublicacao tipo, LocalDate referencia, String texto, String provedor, String modelo,
                      Instant enviadoEm) {
        this.tipo = tipo;
        this.referencia = referencia;
        this.texto = texto;
        this.provedor = provedor;
        this.modelo = modelo;
        this.enviadoEm = enviadoEm;
    }
}
