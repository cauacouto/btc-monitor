package com.example.bc_monitor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Bot do Telegram ({@code telegram.*}). Token e chat vêm do .env / variáveis de ambiente.
 *
 * @param enabled                    desliga o envio de propósito (dev, testes)
 * @param botToken                   token do @BotFather
 * @param chatId                     chat que recebe alertas e resumo
 * @param baseUrl                    API do Telegram (trocável em teste)
 * @param idadeMaximaAlertaMinutos   alerta mais velho que isso (backlog depois de a app ficar fora) não é enviado
 */
@ConfigurationProperties("telegram")
public record TelegramProperties(
        boolean enabled,
        String botToken,
        String chatId,
        String baseUrl,
        int idadeMaximaAlertaMinutos
) {

    public TelegramProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("telegram.base-url é obrigatório");
        }
        if (idadeMaximaAlertaMinutos <= 0) {
            throw new IllegalArgumentException("telegram.idade-maxima-alerta-minutos precisa ser positivo");
        }
    }

    /** Ligado e com token e chat preenchidos. */
    public boolean ativo() {
        return enabled && temValor(botToken) && temValor(chatId);
    }

    private static boolean temValor(String valor) {
        return valor != null && !valor.isBlank();
    }
}
