package com.example.bc_monitor.repository;

import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.enums.Movimento;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface AlertaRepository extends JpaRepository<Alerta, Long> {

    /**
     * Último alerta da moeda naquela direção: base do cooldown, que assim sobrevive a um restart.
     * Cooldown por direção evita o pingue-pongue SUBIU/CAIU quando a janela é larga.
     */
    Optional<Alerta> findTopBySimboloAndDirecaoOrderByDetectadoEmDesc(String simbolo, Movimento direcao);

    /** Houve alerta de movimento da moeda nessa direção depois de {@code desde}? (o marco não repete o que ele já disse) */
    boolean existsBySimboloAndDirecaoAndDetectadoEmAfter(String simbolo, Movimento direcao, Instant desde);

    /** Alertas com {@code detectado_em} em [inicio, fim): contagem do resumo da semana. */
    long countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(Instant inicio, Instant fim);

    /** Alertas de um intervalo [inicio, fim), em ordem: usado no resumo do dia. */
    List<Alerta> findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(Instant inicio, Instant fim);
}
