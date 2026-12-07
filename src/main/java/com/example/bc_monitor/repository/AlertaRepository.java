package com.example.bc_monitor.repository;

import com.example.bc_monitor.entity.Alerta;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface AlertaRepository extends JpaRepository<Alerta, Long> {

    /** Último alerta da moeda: base do cooldown, que assim sobrevive a um restart. */
    Optional<Alerta> findTopBySimboloOrderByDetectadoEmDesc(String simbolo);

    /** Alertas de um intervalo [inicio, fim), em ordem: usado no resumo do dia. */
    List<Alerta> findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(Instant inicio, Instant fim);
}
