package com.example.bc_monitor.service;

import com.example.bc_monitor.client.ia.ClienteChat;
import com.example.bc_monitor.config.IaProperties;
import com.example.bc_monitor.config.IaProperties.Provedor;
import com.example.bc_monitor.dto.RespostaIA;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * Tenta os provedores de IA na ordem configurada até um responder.
 * Modelo descontinuado (404), cota estourada (429), provedor fora (5xx, timeout) ou resposta
 * vazia: registra e passa para o próximo. Se nenhum responder, devolve vazio e quem chamou
 * segue sem IA.
 */
@Service
@Slf4j
public class RoteadorIA {

    private final ClienteChat cliente;
    private final List<Provedor> provedores;

    public RoteadorIA(ClienteChat cliente, IaProperties props) {
        this.cliente = cliente;
        this.provedores = props.provedores();
    }

    public Optional<RespostaIA> gerar(String sistema, String usuario) {
        for (Provedor provedor : provedores) {
            if (!provedor.temChave()) {
                log.debug("IA: {} sem chave, pulando", provedor.nome());
                continue;
            }
            try {
                String texto = cliente.completar(provedor, sistema, usuario);
                log.info("IA: resposta de {} ({}), {} caracteres", provedor.nome(), provedor.modelo(), texto.length());
                return Optional.of(new RespostaIA(provedor.nome(), provedor.modelo(), texto));
            } catch (RuntimeException e) {
                log.warn("IA: {} falhou, tentando o próximo — {}", provedor.nome(), e.getMessage());
            }
        }
        log.warn("IA: nenhum provedor respondeu ({} configurados)", provedores.size());
        return Optional.empty();
    }
}
