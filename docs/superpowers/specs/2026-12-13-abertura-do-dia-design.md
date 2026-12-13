# Abertura do dia às 9h — desenho

**Data:** 2026-12-13 · **Status:** aprovado pelo usuário

## Por quê

O canal parece parado: em dia calmo nenhum alerta dispara (2% em 60 min), e a única mensagem garantida é o
resumo das 21h. Uma mensagem fixa de manhã dá presença previsível sem baixar a régua dos alertas.
É a primeira de três mudanças (depois: alerta de marco de preço; resumo da semana), cada uma em seu PR.

## O que é

Todo dia às 9h de Brasília (12:00 UTC), inclusive fim de semana, uma mensagem curta de texto no canal:

```
☀️ Bom dia! Como o mercado amanheceu — 14/12

BTC  US$ 47.701,18   ▲ +0,8% desde ontem às 21h
ETH  US$ 1.452,30    ▼ −0,4%
SOL  US$ 57,92       ▲ +1,3%
BNB  US$ 441,10      ▲ +0,2%
XRP  US$ 0,7781      ▼ −0,1%

🔔 Alertas da madrugada: nenhum
🤖 Mercado de lado durante a noite, com o SOL puxando leve alta.
```

- **Variação desde as 21h**, não de 24 h: o resumo das 21h já fecha o dia; a abertura mostra só a noite,
  sem repetir metade do resumo. Referência = abertura do candle diário da Binance (00:00 UTC = 21h).
- **Alertas da madrugada:** os da tabela `alerta` entre 00:00 UTC e o envio. Até 3 listados; mais que
  isso, "N alertas" com os 3 primeiros.
- **IA: uma frase** sobre a noite (mesmo `RoteadorIA` do resumo, prompt próprio, curto). Sem resposta da
  IA → a mensagem sai sem a linha 🤖.
- **Só texto**, sem imagem: curta, não compete com o gráfico das 21h.

## Objetivos, não objetivos, antiobjetivos

- Objetivo: uma mensagem por dia às 9h, nunca duplicada, com nova tentativa se falhar.
- Não objetivo: mudar alertas, resumo das 21h, imagem, horário configurável pelo usuário do canal.
- Antiobjetivo: mensagem duplicada (ex.: deploy perto das 9h) ou abertura com números velhos.

## Abordagens consideradas

1. **Reaproveitar a infraestrutura do resumo (escolhida):** serviço + agendador no mesmo padrão do
   `ResumoDiarioService`/`ResumoDiarioScheduler`, candles e IA já existentes, e uma tabela para marcar o
   que já foi publicado. Pouco código novo e o mesmo comportamento de falha que já funciona.
2. **Controle só em memória** ("já enviei hoje"): sem migração, mas um restart entre 9h e 9h30 duplica a
   mensagem. Descartada pelo antiobjetivo.
3. **Usar `resumo_diario` com um tipo:** mistura duas coisas na mesma tabela e quebra o `UNIQUE(data)`.
   Descartada.

## Como (decidido)

- **Tabela nova `publicacao`** (Flyway V2): `tipo` (texto, ex.: `ABERTURA`), `referencia` (DATE),
  `texto`, `provedor`, `modelo`, `enviado_em`; `UNIQUE (tipo, referencia)`. Pensada para servir também ao
  resumo da semana (`SEMANAL`). O `resumo_diario` fica como está.
- **Agendamento:** 12:00, 12:15 e 12:30 UTC (`abertura.cron`). Serviço idempotente: rodadas extras só
  agem se a primeira falhou. **Sem geração na subida** do app: abertura das 9h depois das 9h30 não faz
  sentido; se as três rodadas falharem, o dia fica sem abertura.
- **Janela de validade:** só envia entre 12:00 e 13:00 UTC (protege contra relógio/agendamento errado).
- **Dados:** para cada moeda, `buscarKlines(simbolo, "1d", 1)` (candle aberto do dia: abertura = 21h,
  fechamento = preço atual). Moeda que falhar fica de fora; nenhuma moeda → não envia (tenta na próxima).
- **Grava a publicação só depois de enviar** (falha de envio = nova tentativa), como o resumo.
- **Telegram desligado** (`telegram.ativo()` falso) → não envia nem grava.
- **Métrica:** contador `btc.aberturas{resultado=enviado|sem_dados|falha}`, como `btc.resumos`.
- **Testes:** formatação da mensagem (`MensagemAbertura`, lógica pura, sem Spring), regra de não duplicar,
  fora da janela, sem dados, sem IA, falha do Telegram não grava.

## Fica para quem implementar

Nomes exatos de classes/métodos, texto do prompt da IA (limite de ~200 caracteres, sem emojis nem
markdown, em português), formatação dos preços (reaproveitar `MensagemAlerta.preco`), sinais ▲/▼ e
alinhamento (o Telegram não usa fonte monoespaçada fora de `<code>`/`<pre>`).
