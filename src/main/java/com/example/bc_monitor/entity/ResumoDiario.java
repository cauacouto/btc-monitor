package com.example.bc_monitor.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * Resumo de um dia (UTC). {@code provedor} e {@code modelo} ficam nulos
 * quando nenhuma IA respondeu e o resumo saiu só com os números.
 */
@Entity
@Table(name = "resumo_diario")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ResumoDiario {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private LocalDate data;

    @Column(length = 50)
    private String provedor;

    @Column(length = 100)
    private String modelo;

    @Column(nullable = false, columnDefinition = "text")
    private String texto;

    @Column(name = "criado_em", nullable = false)
    private Instant criadoEm;

    @Column(name = "enviado_em")
    private Instant enviadoEm;

    public ResumoDiario(LocalDate data, String provedor, String modelo, String texto, Instant criadoEm) {
        this.data = data;
        this.provedor = provedor;
        this.modelo = modelo;
        this.texto = texto;
        this.criadoEm = criadoEm;
    }

    public void marcarEnviado(Instant quando) {
        this.enviadoEm = quando;
    }
}
