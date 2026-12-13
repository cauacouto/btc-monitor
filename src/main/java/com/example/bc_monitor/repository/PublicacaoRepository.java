package com.example.bc_monitor.repository;

import com.example.bc_monitor.entity.Publicacao;
import com.example.bc_monitor.enums.TipoPublicacao;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;

public interface PublicacaoRepository extends JpaRepository<Publicacao, Long> {

    boolean existsByTipoAndReferencia(TipoPublicacao tipo, LocalDate referencia);
}
