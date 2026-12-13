package com.example.bc_monitor.repository;

import com.example.bc_monitor.entity.Marco;
import org.springframework.data.jpa.repository.JpaRepository;

import java.math.BigDecimal;
import java.time.Instant;

public interface MarcoRepository extends JpaRepository<Marco, Long> {

    /** O mesmo marco (moeda + valor) já saiu depois de {@code desde}, em qualquer direção? */
    boolean existsBySimboloAndValorAndDetectadoEmAfter(String simbolo, BigDecimal valor, Instant desde);

    /** Marcos com {@code detectado_em} em [inicio, fim): contagem do resumo da semana. */
    long countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(Instant inicio, Instant fim);
}
