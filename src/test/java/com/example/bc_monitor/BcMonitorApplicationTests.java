package com.example.bc_monitor;

import com.example.bc_monitor.entity.Alerta;
import com.example.bc_monitor.entity.Marco;
import com.example.bc_monitor.enums.Movimento;
import com.example.bc_monitor.enums.TipoPublicacao;
import com.example.bc_monitor.repository.AlertaRepository;
import com.example.bc_monitor.repository.MarcoRepository;
import com.example.bc_monitor.repository.PublicacaoRepository;
import com.example.bc_monitor.repository.ResumoDiarioRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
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

    @Autowired
    private MarcoRepository marcoRepository;

    @Test
    void marcoComparaPorValorNoPostgres() {
        // a regra das 24 h compara o valor calculado (48000, 0.05 × 16) com o gravado em NUMERIC(20, 8)
        Instant em2000 = Instant.parse("2000-01-01T00:00:00Z");
        marcoRepository.save(new Marco("BTCUSDT", new BigDecimal("48000"), Movimento.SUBIU, new BigDecimal("48010"), em2000));
        marcoRepository.save(new Marco("XRPUSDT", new BigDecimal("0.05").multiply(BigDecimal.valueOf(16)), Movimento.SUBIU,
                new BigDecimal("0.8001"), em2000));

        assertThat(marcoRepository.existsBySimboloAndValorAndDetectadoEmAfter("BTCUSDT", new BigDecimal("48000.00000000"),
                em2000.minusSeconds(1))).isTrue();
        assertThat(marcoRepository.existsBySimboloAndValorAndDetectadoEmAfter("XRPUSDT", new BigDecimal("0.8"),
                em2000.minusSeconds(1))).isTrue();
    }

    @Test
    void contextoSobeEOSchemaDoFlywayBateComAsEntidades() {
        // consultas derivadas rodando de verdade no Postgres: tabelas, colunas e tipos conferem
        assertThat(alertaRepository.findByDetectadoEmGreaterThanEqualAndDetectadoEmLessThanOrderByDetectadoEm(
                Instant.parse("2000-01-01T00:00:00Z"), Instant.parse("2000-01-02T00:00:00Z"))).isEmpty();
        assertThat(resumoDiarioRepository.existsByData(LocalDate.of(2000, 1, 1))).isFalse();
        assertThat(publicacaoRepository.existsByTipoAndReferencia(TipoPublicacao.ABERTURA, LocalDate.of(2000, 1, 1)))
                .isFalse();
        assertThat(marcoRepository.existsBySimboloAndValorAndDetectadoEmAfter("BTCUSDT", new BigDecimal("48000"),
                Instant.parse("2000-01-01T00:00:00Z"))).isFalse();
        assertThat(alertaRepository.existsBySimboloAndDirecaoAndDetectadoEmAfter("BTCUSDT", Movimento.SUBIU,
                Instant.parse("2000-01-01T00:00:00Z"))).isFalse();
        assertThat(alertaRepository.countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(
                Instant.parse("1990-01-01T00:00:00Z"), Instant.parse("1990-01-02T00:00:00Z"))).isZero();
        assertThat(marcoRepository.countByDetectadoEmGreaterThanEqualAndDetectadoEmLessThan(
                Instant.parse("1990-01-01T00:00:00Z"), Instant.parse("1990-01-02T00:00:00Z"))).isZero();
    }

    @Test
    void alertaAcumuladoVoltaDoBancoComAReferenciaOriginal() {
        Instant em1999 = Instant.parse("1999-06-01T18:00:00Z");
        alertaRepository.save(new Alerta("ETHUSDT", Movimento.CAIU, new BigDecimal("100"), new BigDecimal("96"),
                new BigDecimal("-4.0000"), 60, em1999, true));

        Alerta lido = alertaRepository.findTopBySimboloAndDirecaoOrderByDetectadoEmDesc("ETHUSDT", Movimento.CAIU)
                .orElseThrow();
        assertThat(lido.isAcumulado()).isTrue();
        assertThat(lido.getPrecoReferencia()).isEqualByComparingTo("100");
    }
}
