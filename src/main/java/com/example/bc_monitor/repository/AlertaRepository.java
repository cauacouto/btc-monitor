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

    /** Alertas de um intervalo [inicio, fim), em ordem: usado no resumo do dia. */
    List<Alerta> findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(Instant inicio, Instant fim);
}
