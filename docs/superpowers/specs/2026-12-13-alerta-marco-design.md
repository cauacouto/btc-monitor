# Alerta de marco de preço — desenho

**Data:** 2026-12-13 · **Status:** aprovado pelo usuário

## Por quê

O canal parece parado em dias calmos. O alerta de 2% em 60 min só sai em movimento brusco; um aviso
quando o preço cruza um número redondo ("BTC passou de 48 mil") fala a língua de quem acompanha e
aparece mesmo em subida lenta. É a segunda de três mudanças (antes: abertura das 9h; depois: resumo
da semana).

## O que é

Quando uma moeda cruza um múltiplo do seu degrau, sai no canal:

```
🎯 BTC passou de US$ 48.000 ▲
Agora: US$ 48.012,40 · 14/12 15:32 (Brasília)
```

```
🎯 ETH voltou abaixo de US$ 1.450 ▼
Agora: US$ 1.449,10 · 14/12 15:32 (Brasília)
```

- **Degraus por moeda** (configuráveis): BTC 1000, ETH 50, SOL 5, BNB 25, XRP 0,05.
  Simulação com 1 ano de candles de 1 h: ~4,9 marcos/dia somando as 5 moedas
  (BTC 1,6 · ETH 1,2 · XRP 0,9 · BNB 0,6 · SOL 0,6), antes da regra que evita repetir o alerta de 2%.
- **Um marco por cruzamento:** se o preço atravessar vários de uma vez, anuncia só o mais distante.
- **Contra vai-e-volta:** o mesmo marco (moeda + valor) não é anunciado de novo por 24 h, em nenhuma direção.
- **Sem repetir o alerta de 2%:** se a moeda teve alerta de movimento na mesma direção na última hora,
  o marco não sai.
- **Na subida do app** não anuncia nada: a primeira leitura de cada moeda só marca a faixa atual.

## Objetivos, não objetivos, antiobjetivos

- Objetivo: ~1 marco por moeda por dia, nunca dois avisos do mesmo marco em 24 h.
- Não objetivo: marcos escolhidos pelo usuário do canal, degraus que se ajustam sozinhos ao preço,
  mudar o alerta de 2%.
- Antiobjetivo: rajada de marcos com o preço oscilando em volta de um número; marco repetindo um alerta
  de 2% que **já saiu** (mesma moeda e direção na última hora); marco anunciado na subida do app ou com
  leitura velha.
- **Decisão do usuário (2026-12-13, após a revisão):** num movimento forte, o marco costuma sair
  **antes** do alerta de 2% (o preço cruza o número redondo no meio do caminho; ~96% dos alertas do BTC).
  As duas mensagens saem: o marco avisa cedo e o alerta confirma a força. Só o caso inverso (alerta antes)
  é calado, inclusive quando os dois vêm da mesma leitura (o notificador reconsulta o alerta).

## Abordagens consideradas

1. **Mesmo caminho do alerta de 2% (escolhida, decisão do implementador):** detector próprio no tópico
   `btc.precos` (grupo `detector-marco`) → grava em `marco` no Postgres → publica em `btc.marcos` →
   notificador próprio → Telegram, com descarte de evento velho e marcação de enviado. Consistente com
   a arquitetura (cada etapa desacoplada pelo Kafka) e reaproveita as proteções que já funcionam.
2. **Detector manda direto ao Telegram:** menos código, mas a detecção passa a esperar a rede do
   Telegram e perde o padrão detectar → tópico → notificar. Descartada.
3. **Reusar a tabela/tópico `alerta`:** o marco não tem janela nem variação percentual; misturar
   quebraria cooldown, resumo e abertura, que contam alertas. Descartada.

## Como (decidido)

- **Detecção:** por moeda, guarda em memória o último preço visto. A cada leitura nova (em ordem,
  não atrasada — mesma regra de atraso do detector de movimento, `btc.alerta.atraso-maximo-segundos`),
  calcula os múltiplos do degrau entre o preço anterior e o atual: subida = múltiplos em
  (anterior, atual]; queda = múltiplos em [atual, anterior). Pega o mais distante. Moeda sem degrau
  configurado é ignorada.
- **Regras antes de anunciar:** (a) nenhum `marco` da mesma moeda e valor nas últimas 24 h;
  (b) nenhum `alerta` da mesma moeda e direção nos últimos 60 min.
- **Tabela `marco`** (Flyway V3): `simbolo`, `valor`, `direcao` (SUBIU/CAIU), `preco_atual`,
  `detectado_em`, `notificado_em`; índice por (simbolo, valor, detectado_em).
- **Tópico `btc.marcos`** e evento `MarcoAtingido` (dto); notificador descarta evento mais velho que
  `telegram.idade-maxima-alerta-minutos` e não reenvia marco já notificado.
- **Configuração:** `btc.marco.degraus.BTCUSDT=1000` etc.; `btc.marco.repeticao-horas=24`.
- **Métrica:** contador `btc.marcos{simbolo,direcao}`.
- **Testes:** regra pura (`RegraMarco`: múltiplos cruzados, o mais distante, sem cruzamento, preço
  exatamente no marco), detector (primeira leitura, repetição em 24 h, alerta de 2% recente, leitura
  atrasada/fora de ordem), mensagem, notificador (velho, já enviado, Telegram desligado).

## Fica para quem implementar

Nomes exatos, formatação do valor do marco (`US$ 48.000`, `US$ 0,80` — reaproveitar
`MensagemAlerta.preco` sem casas quando inteiro), detalhes de configuração do Kafka seguindo os
factories existentes.
