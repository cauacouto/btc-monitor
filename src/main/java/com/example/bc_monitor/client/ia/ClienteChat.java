package com.example.bc_monitor.client.ia;

import com.example.bc_monitor.config.IaProperties.Provedor;

/** Uma pergunta a um provedor de IA. Interface para o roteador ser testado com clientes falsos. */
public interface ClienteChat {

    /**
     * @return o texto da resposta, nunca vazio
     * @throws RuntimeException qualquer falha (rede, HTTP, resposta vazia): o roteador passa para o próximo
     */
    String completar(Provedor provedor, String sistema, String usuario);
}
