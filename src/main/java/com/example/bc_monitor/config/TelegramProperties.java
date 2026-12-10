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
 * @param ambiente                   {@code prd} em produção; qualquer outro valor (ou vazio) conta como fora de produção
 * @param botProducao                @ do bot que publica em produção: só ele publica em prd, e só em prd
 */
@ConfigurationProperties("telegram")
public record TelegramProperties(
        boolean enabled,
        String botToken,
        String chatId,
        String baseUrl,
        int idadeMaximaAlertaMinutos,
        String ambiente,
        String botProducao
) {

    private static final String PRODUCAO = "prd";

    public TelegramProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("telegram.base-url é obrigatório");
        }
        if (idadeMaximaAlertaMinutos <= 0) {
            throw new IllegalArgumentException("telegram.idade-maxima-alerta-minutos precisa ser positivo");
        }
        if (!temValor(botProducao)) {
            throw new IllegalArgumentException("telegram.bot-producao é obrigatório");
        }
    }

    /** Só {@code prd} é produção: ambiente vazio ou desconhecido fica do lado seguro. */
    public boolean producao() {
        return ambiente != null && PRODUCAO.equalsIgnoreCase(ambiente.strip());
    }

    /** Ligado e com token e chat preenchidos. */
    public boolean ativo() {
        return enabled && temValor(botToken) && temValor(chatId);
    }

    private static boolean temValor(String valor) {
        return valor != null && !valor.isBlank();
    }
}
