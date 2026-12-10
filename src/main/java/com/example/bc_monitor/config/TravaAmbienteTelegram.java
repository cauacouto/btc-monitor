package com.example.bc_monitor.config;

import com.example.bc_monitor.client.TelegramClient;
import com.example.bc_monitor.client.TelegramClient.TelegramIndisponivelException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Confere na subida, antes de os listeners do Kafka e o resumo começarem, se o token do
 * Telegram é de um bot que pode publicar neste ambiente. Combinação errada derruba a subida.
 * Telegram fora do ar não derruba: o {@link TelegramClient} confere de novo antes do primeiro
 * envio e não manda nada enquanto não conseguir.
 */
@Component
@Slf4j
public class TravaAmbienteTelegram implements SmartInitializingSingleton {

    private final TelegramClient telegram;

    public TravaAmbienteTelegram(TelegramClient telegram) {
        this.telegram = telegram;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!telegram.ativo()) {
            return;
        }
        try {
            telegram.conferirBot();
        } catch (TelegramIndisponivelException e) {
            log.warn("não deu para conferir o bot do Telegram na subida, confiro antes do primeiro envio: {}", e.getMessage());
        }
    }
}
