package com.example.bc_monitor;

import com.example.bc_monitor.enums.TipoPublicacao;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.PublicacaoRepository;
import com.example.bc_monitor.repository.ResumoDiarioRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sobe a aplicação inteira contra Postgres e Kafka de verdade (docker compose local ou
 * service containers no CI). Valida o que os unitários não pegam: migrations do Flyway,
 * entidades batendo com o schema (ddl-auto=validate), ligação dos beans e das factories do Kafka.
 * Nada sai para fora: Telegram desligado e resumo na subida desligado.
 * <pre>
 * ./mvnw test -Dgroups=integracao -Dtestes.excluidos=nenhum
 * </pre>
 */
@Tag("integracao")
@SpringBootTest(properties = {
        "telegram.enabled=false",
        "resumo.gerar-na-subida=false"
})
class BcMonitorApplicationTests {

    @Autowired
    private AlertaRepository alertaRepository;

    @Autowired
    private ResumoDiarioRepository resumoDiarioRepository;

    @Autowired
    private PublicacaoRepository publicacaoRepository;

    @Test
    void contextoSobeEOSchemaDoFlywayBateComAsEntidades() {
        // consultas derivadas rodando de verdade no Postgres: tabelas, colunas e tipos conferem
        assertThat(alertaRepository.findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(
                Instant.parse("2000-01-01T00:00:00Z"), Instant.parse("2000-01-02T00:00:00Z"))).isEmpty();
        assertThat(resumoDiarioRepository.existsByData(LocalDate.of(2000, 1, 1))).isFalse();
        assertThat(publicacaoRepository.existsByTipoAndReferencia(TipoPublicacao.ABERTURA, LocalDate.of(2000, 1, 1)))
                .isFalse();
    }
}
