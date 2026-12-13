# Resumo da semana (domingo 10h) — desenho

**Data:** 2026-12-13 · **Status:** aprovado pelo usuário

## Por quê

Terceira das três mudanças para o canal não parecer parado (antes: abertura das 9h e marcos de preço).
Uma peça semanal, mais "editorial", que vale guardar e compartilhar, sem virar spam.

## O que é

Todo **domingo às 10h de Brasília (13:00 UTC)**, um cartão com imagem e legenda sobre os 7 dias até
**sábado às 21h de Brasília** (domingo 00:00 UTC), o fechamento do último resumo diário.

Legenda (HTML do Telegram):

```
🗓️ Resumo da semana — 13/12 a 19/12

🏆 Melhor: SOL +8,40%
📉 Pior: XRP −3,10%
🔔 12 alertas e 9 marcos de preço na semana

<análise da IA, 2 a 3 frases>

Resumo automático gerado por IA a partir de dados da Binance. Não é recomendação de investimento.
```

Imagem: o mesmo cartão do resumo diário (`GraficoResumo`), com título "Resumo da semana", subtítulo
com o período e "Alertas na semana" no rodapé. Por moeda: preço de sábado às 21h, variação da semana,
mini gráfico da semana e faixa mínima–máxima da semana.

- **Período:** dias UTC de domingo a sábado (`inicio` = domingo anterior 00:00 UTC, `fim` = este
  domingo 00:00 UTC). O rótulo usa as datas UTC, como o resumo diário ("13/12 a 19/12").
- **Números da semana por moeda:** a partir dos 7 candles diários (`1d`) da Binance: abertura do
  primeiro, máxima das máximas, mínima das mínimas, fechamento do último, soma do volume. Mini gráfico
  com os 42 candles de 4 h.
- **Contagens:** alertas (`alerta`) e marcos (`marco`) com `detectado_em` em [inicio, fim).
- **IA:** 2 a 3 frases sobre a semana (mesmo `RoteadorIA`, mesmas regras do resumo: só números do
  JSON, sem recomendação, sem markdown). Sem resposta → "Análise automática indisponível nesta semana".
- **Imagem falhou ou foi recusada →** só texto, com uma linha por moeda (como o resumo diário).

## Objetivos, não objetivos, antiobjetivos

- Objetivo: um resumo por semana, nunca duplicado, com nova tentativa se falhar.
- Não objetivo: horário configurável pelo leitor, semanas passadas sob demanda, comparação entre
  semanas.
- Antiobjetivo: resumo duplicado; números de semana incompleta (candle de dia não fechado); sair fora
  do domingo de manhã.

## Abordagens consideradas

1. **Reaproveitar resumo diário e abertura (escolhida):** `GraficoResumo` ganha título, subtítulo e
   rótulo do rodapé como parâmetros (o diário continua igual); `ResumoMoeda` serve à semana sem
   mudança; idempotência em `publicacao` com o tipo novo `SEMANAL` (sem migração); serviço e
   agendador no padrão do `AberturaService`/`AberturaScheduler`.
2. **Cartão novo só para a semana:** mais liberdade visual, mas duplica ~250 linhas de Java2D.
   Descartada.
3. **Candle semanal (`1w`) da Binance:** fecha domingo às 21h de Brasília, não às 10h; não serve ao
   horário escolhido. Descartada.

## Como (decidido)

- **Agendamento:** domingo 13:00, 13:15 e 13:30 UTC (`semanal.cron=0 0,15,30 13 * * SUN`), sem geração
  na subida. Só publica se o dia for domingo e o relógio estiver em [13:00, 14:00) UTC.
- **Dados válidos:** a moeda entra só se vierem 7 candles diários fechados, o primeiro aberto em
  `inicio` e o último fechado antes de `fim`. Nenhuma moeda → não publica (tenta na próxima rodada).
- **Grava `publicacao` (SEMANAL, referencia = o domingo)** só depois de enviar.
- **Telegram desligado →** nem envia nem grava.
- **Métrica:** `btc.semanais{resultado=enviado|sem_dados|falha}`.
- **Testes:** cartão semanal (título/rodapé), mensagem (melhor/pior, contagens, sem IA, só texto),
  serviço (não duplica, fora do domingo/horário, semana incompleta, Telegram fora do ar não grava,
  imagem recusada vai só texto), agendador.

## Fica para quem implementar

Nomes exatos, prompt da IA, layout fino do subtítulo, contagem de marcos via consulta derivada.
