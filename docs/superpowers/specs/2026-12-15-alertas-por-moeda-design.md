# Alertas por moeda: menos repetição no canal

Data: 2026-12-15

## Problema

O canal ficou poluído. Exemplo real: o BTC cai 2% às 15h e sai um alerta. Às 18h cai mais 2% e sai outro.
O cooldown era de 60 min: depois dele, cada nova perna de 2% na janela de 60 min virava um alerta novo.

Além disso:
- as 5 moedas tinham a mesma regra, então numa queda do mercado as 5 alertavam juntas;
- SOL e XRP, que oscilam mais, disparavam demais;
- os marcos de preço, com degraus a ~2–4% do preço, saíam junto com os alertas.

## Decisões

1. **Limiar e cooldown por moeda** (`btc.alerta.moedas.<SIMBOLO>.*`):

   | moeda | 1 h | 4 h | cooldown |
   |---|---|---|---|
   | BTCUSDT | 2% | 5% | 4 h |
   | BNBUSDT | 2% | 5% | 4 h |
   | ETHUSDT | 2,5% | 6% | 4 h |
   | SOLUSDT | 4% | 10% | 6 h |
   | XRPUSDT | 4% | 10% | 6 h |

2. **Movimento acumulado dentro do cooldown** (o cooldown precisa ser ≥ a janela média, senão a janela de 4 h repetiria o mesmo topo depois do cooldown). Depois de um alerta, a moeda não repete na mesma direção até o cooldown vencer. A exceção é o movimento somado desde a referência do 1º alerta (a máxima antes da queda ou a mínima antes da alta) chegar ao dobro do último aviso. A cadeia fica 2% → 4% → 8%, sempre contra o mesmo topo ou fundo. A mensagem diz "segue caindo: 4,00% no acumulado".
   - BTC 100k → 98k às 15h: "caiu 2,00% em 1 h".
   - Às 18h a 96k: "segue caindo: 4,00% no acumulado".
   - Às 18h em 98k, depois de ter voltado a 100k: nada.

3. **Janela de 4 h.** Ela só é avaliada se a de 1 h não deu nada. Pega a subida ou queda lenta que nunca bate o limiar curto. Segue a mesma cadeia de cooldown, então o mesmo movimento não avisa duas vezes.

4. **Efeito manada.** Se o BTC alertou na mesma direção nos últimos **60 min**, uma altcoin só gera alerta **novo** se andar 1,5× o próprio limiar, ou seja, se se descolou do mercado. O mesmo vale se o BTC está andando agora nessa direção pelo menos o limiar dele ÷ 1,5 (2/3). O acumulado não passa por esse filtro, porque já tem uma barra maior.
   - Os 60 min substituem os 30 min do pedido original. O alerta barrado não é gravado e a janela de 1 h guarda o topo por até 60 min, então com 30 min a altcoin só alertaria meia hora depois. A configuração exige `manada.minutos ≥ janela-minutos`.
   - O "BTC andando agora" cobre a corrida entre partições do Kafka: na mesma coleta, a leitura do ETH pode chegar antes de o alerta do BTC estar gravado.

5. **Marcos com degraus maiores:** BTC 2000, ETH 100, SOL 10, BNB 50, XRP 0,10.

Decisão explícita: o acumulado só é olhado quando alguma das janelas passou do limiar da moeda (a leitura é "candidata"). Uma descida muito lenta, que nunca bate 2% em 1 h nem 5% em 4 h, não gera "segue caindo". Isso é proposital: menos mensagens.

O resumo das 21h e a abertura das 9h mostram o alerta acumulado como "no acumulado", e não "em 1 h", e mandam `acumulado: true` para a IA.

## Fora do escopo

- Juntar várias moedas numa única mensagem "mercado em queda": pode virar um PR futuro.
- Janela de 24 h: ela se sobrepõe à abertura das 9h e ao resumo das 21h.

## Dados

- Migração V4: `alerta.acumulado boolean not null default false`.
- `janela_minutos` passa a valer 60 ou 240. No acumulado, guarda a janela da leitura que disparou.
- `MovimentoRelevante` ganha o campo `acumulado`. Evento antigo sem o campo é lido como `false`.
