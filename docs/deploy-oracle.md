# Deploy na Oracle Cloud (Always Free)

Roda tudo (app, Kafka e Postgres) numa VM ARM gratuita da Oracle, com `docker compose`.
Nenhuma porta fica aberta para a internet além do SSH: a aplicação só faz conexões de saída
(Binance, Telegram e provedores de IA).

```
VM Oracle A1 (Ubuntu, ARM)
└── docker compose (docker-compose.prod.yml)
    ├── app        ← imagem buildada do Dockerfile, lê o .env
    ├── kafka      ← só rede interna
    ├── postgres   ← só rede interna, dados em volume
    └── kafka-ui   ← opcional, só em 127.0.0.1 (túnel SSH)
```

## 1. Conta

1. Crie a conta em <https://www.oracle.com/cloud/free/>. Pede cartão para validar, mas os recursos
   *Always Free* não são cobrados.
2. **Home region: Brazil East (São Paulo).** A escolha é definitiva, e os recursos gratuitos só existem
   na home region. São Paulo também evita o bloqueio que a Binance aplica a IPs dos EUA.
3. **Recomendado: converta a conta para Pay As You Go** (Billing → Upgrade). Os recursos Always Free
   continuam grátis, e isso evita a **recuperação de VM ociosa**: em contas gratuitas, a Oracle pode
   desligar uma VM que passe 7 dias com CPU, rede e memória abaixo de 20%, e este projeto fica quase
   sempre ocioso. Depois do upgrade, crie um alerta de orçamento (Billing → Budgets) de R$ 1 para ser
   avisado de qualquer cobrança.

## 2. VM

Compute → Instances → **Create instance**:

| Campo | Valor |
|---|---|
| Image | Canonical Ubuntu 24.04 (a versão **aarch64**) |
| Shape | `VM.Standard.A1.Flex`, **2 OCPU e 12 GB** (o gratuito vai até 4 OCPU e 24 GB no total) |
| Rede | VCN padrão, sub-rede pública, com IP público |
| SSH | gere ou envie sua chave pública e guarde a privada |

"Out of capacity": falta de máquina ARM em São Paulo é comum. Tente de novo mais tarde ou troque o
Availability Domain.

**Não adicione regras de entrada** na Security List: a padrão libera só a porta 22, e é tudo que precisa.

## 3. Preparar a VM

```bash
ssh -i ~/.ssh/sua-chave ubuntu@IP_DA_VM

# Docker + compose (script oficial)
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker ubuntu
exit   # saia e entre de novo para o grupo docker valer
```

O Ubuntu da Oracle já vem com `unattended-upgrades` ligado: as atualizações de segurança do sistema
se instalam sozinhas.

## 4. Primeiro deploy

```bash
git clone https://github.com/cauacouto/btc-monitor.git
cd btc-monitor

cp .env.example .env
chmod 600 .env
nano .env
```

No `.env`, preencha:

- `DB_USER` e `DB_PASSWORD`: o usuário que quiser e uma senha forte (`openssl rand -base64 24`).
- `TELEGRAM_BOT_TOKEN` e `TELEGRAM_CHAT_ID`.
- `GROQ_API_KEY` e, se tiver, as chaves dos outros provedores de IA.

Não precisa mexer em `DB_URL` nem em `KAFKA_HOST`: o compose de produção aponta para os contêineres.

```bash
./scripts/deploy.sh
```

O primeiro build leva alguns minutos, porque baixa as dependências do Maven dentro do Docker.

## 5. Conferir

```bash
docker compose -f docker-compose.prod.yml ps          # postgres e kafka "healthy", app "running"
docker compose -f docker-compose.prod.yml logs -f app
```

No log da app devem aparecer, nesta ordem:

1. `Successfully applied 1 migration` (só no primeiro deploy)
2. `janela de BTCUSDT aquecida com 59 candles de 1 min`, uma linha por moeda
3. `preço coletado: ...` a cada 30 s
4. `resumo de AAAA-MM-DD enviado`: na primeira subida chega no Telegram o resumo do dia anterior

Se aparecer `HTTP 451` ao falar com a Binance, o IP foi bloqueado. Coloque no `.env`
`BINANCE_BASE_URL=https://data-api.binance.vision` e rode o deploy de novo.

## 6. Operação

| Tarefa | Comando |
|---|---|
| Atualizar para a última versão da `main` | `./scripts/deploy.sh` |
| Ver logs | `docker compose -f docker-compose.prod.yml logs -f app` |
| Reiniciar a app | `docker compose -f docker-compose.prod.yml restart app` |
| Mudar um valor do `.env` | editar e rodar `docker compose -f docker-compose.prod.yml up -d app` |
| Kafka UI | na VM: `docker compose -f docker-compose.prod.yml --profile ui up -d kafka-ui`; no seu PC: `ssh -L 8081:localhost:8081 ubuntu@IP_DA_VM` e abra <http://localhost:8081> |
| Consultar o banco | `docker compose -f docker-compose.prod.yml exec postgres psql -U SEU_DB_USER btc_monitor` |
| Backup do banco | `docker compose -f docker-compose.prod.yml exec -T postgres pg_dump -U SEU_DB_USER btc_monitor > backup-$(date +%F).sql` |

Os contêineres têm `restart: unless-stopped`: voltam sozinhos se a VM reiniciar.
Os logs do Docker estão limitados a 30 MB por contêiner, e os tópicos do Kafka guardam 7 dias.

## Riscos conhecidos

| Risco | Mitigação |
|---|---|
| A Oracle recupera VM ociosa em conta gratuita | Converter para Pay As You Go, com alerta de orçamento (passo 1.3) |
| Falta de capacidade ARM em São Paulo | Tentar de novo ou trocar o Availability Domain |
| A Binance bloqueia o IP | `BINANCE_BASE_URL=https://data-api.binance.vision` |
| Um provedor de IA tira o modelo do ar | O roteador passa para o próximo, e o resumo sai mesmo sem IA |
| A VM é perdida | O código está no GitHub e o `.env` precisa de cópia sua fora da VM; o banco guarda só alertas e resumos (backup acima) |
