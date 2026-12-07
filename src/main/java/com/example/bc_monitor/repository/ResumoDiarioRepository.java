package com.example.bc_monitor.repository;

import com.example.bc_monitor.entity.ResumoDiario;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;

public interface ResumoDiarioRepository extends JpaRepository<ResumoDiario, Long> {

    boolean existsByData(LocalDate data);

    Optional<ResumoDiario> findByData(LocalDate data);
}
