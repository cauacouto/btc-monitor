# Alerta organizado em linhas

**Data:** 2026-12-10 · **Tamanho:** mudança pequena (só a formatação do alerta)

> **Revertido em 2026-12-10.** Implementado no PR #12 e desfeito depois de o usuário ver o formato no chat de dev: o alerta voltou ao formato de 3 linhas.

## Por quê

Com o canal público (CryptoPulse), o alerta precisa ser lido de relance. O usuário gostou de um
estilo em que cada informação fica na sua linha, com um título que diz o que aconteceu.

## Como fica

```
Alerta de alta · #BTC
🟢 +4,2% em 60 min
Preço: US$ 98.420,00
Mín. da janela: US$ 94.450,00
07/12 14:32 (Brasília)
```
```
Alerta de queda · #XRP
🔴 −3,1% em 60 min
Preço: US$ 2,1834
Máx. da janela: US$ 2,2533
07/12 14:32 (Brasília)
```

- Linha 1: "Alerta de alta" ou "Alerta de queda" em negrito, `·`, hashtag da moeda sem o sufixo
  `USDT` (`BTCUSDT` → `#BTC`). Símbolo sem `USDT` no fim fica inteiro.
- Linha 2: 🟢 (alta) ou 🔴 (queda), variação com sinal (`+` ou `−`, sinal de menos tipográfico) e
  **uma casa decimal**, e a janela em minutos.
- Linha 3: preço atual. Linha 4: mínima (alta) ou máxima (queda) da janela.
- Linha 5: horário da detecção em Brasília, em itálico, como hoje.

## Abordagens

- **Reorganizar o alerta com os dados atuais (escolhida):** só muda `MensagemAlerta`, sem dado novo.
- Acrescentar volume, liquidações ou baleias (como na imagem de referência): cada um é uma fonte de
  dados nova; fica para depois, um por vez. Baleias esbarra no custo zero.

## Decisões do Claude (o usuário pode mudar)

- 🟢/🔴 (escolha do usuário, depois de considerar ▲/▼): o Telegram não colore texto, e as bolinhas são a forma de ter verde/vermelho.
- Uma casa decimal na variação; os preços mantêm as casas de hoje (`MensagemAlerta.preco`).
- O resumo diário não muda; `MensagemAlerta.percentual` (duas casas) continua para quem já usa.

## Fora do escopo

Kafka, banco, detector, trava de ambiente e resumo diário.
