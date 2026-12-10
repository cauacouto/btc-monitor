# Deploy na Oracle Cloud (Always Free)

Roda tudo (app, Kafka e Postgres) numa VM ARM gratuita da Oracle, com `docker compose`.
Nenhuma porta fica aberta para a internet além do SSH: a aplicação só faz conexões de saída
(Binance, Telegram e provedores de IA).

```
VM Oracle A1 (Ubuntu, ARM)
└── docker compose (docker-compose.prod.yml)
    ├── app        ← imagem buildada do Dockerfile, segredos do Doppler
    ├── kafka      ← só rede interna
    ├── postgres   ← só rede interna, dados em volume
    ├── otel-collector, prometheus, loki   ← só rede interna
    ├── grafana, jaeger                     ← só em 127.0.0.1 (túnel SSH)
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

## 4. Segredos no Doppler

Os segredos ficam no [Doppler](https://www.doppler.com) e entram na aplicação como variáveis de
ambiente (`doppler run`), sem nenhum arquivo de segredo no disco da VM.

1. Crie a conta (o plano gratuito basta) e um projeto (aqui ele se chama `cryptobot`). Ele já vem com
   as configs `dev`, `stg` e `prd`. **Os nomes dos segredos precisam ser exatamente os da tabela**: a
   aplicação lê esses nomes, e o `deploy.sh` para se faltar algum obrigatório.
2. Em **`prd`**, cadastre:

   | Segredo | Obrigatório | Valor |
   |---|---|---|
   | `DB_USER` | sim | usuário do Postgres, ex.: `btc` |
   | `DB_PASSWORD` | sim | senha forte: `openssl rand -base64 24` |
   | `TELEGRAM_BOT_TOKEN` | sim | token do bot de produção (@Cryptooiabot). A app confere no `getMe` e não sobe com outro bot em prd |
   | `TELEGRAM_CHAT_ID` | sim | id do seu chat com o bot |
   | `GROQ_API_KEY` | não | <https://console.groq.com/keys> |
   | `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_TOKEN` | não | segundo provedor de IA |
   | `OPENROUTER_API_KEY` | não | terceiro provedor de IA |
   | `GROQ_MODELO`, `CLOUDFLARE_MODELO`, `OPENROUTER_MODELO` | não | só para trocar o modelo padrão |
   | `BINANCE_BASE_URL` | não | só se a Binance bloquear o IP |
   | `GRAFANA_ADMIN_PASSWORD` | sim | senha do usuário `admin` do Grafana: `openssl rand -base64 24` |
   | `OPS_TELEGRAM_BOT_TOKEN`, `OPS_TELEGRAM_CHAT_ID` | não | bot que recebe os alertas de operação do Grafana (aqui, o de dev); sem eles os alertas ficam só no Grafana |

   **Não crie os opcionais com valor vazio**: vazio substitui o padrão do `application.properties`.
   Se não for usar, não cadastre.
3. Em `prd` → **Access → Generate Service Token** (só leitura). É a credencial que a VM usa para ler os
   segredos de `prd` e nada mais.

**Chaves novas:** se um token já esteve num arquivo local ou num chat, gere outro antes de cadastrar.

- **Telegram:** @BotFather → `/revoke` → escolha o bot → copie o token novo. O antigo para de funcionar
  na hora, e o `chat_id` não muda.
- **Groq:** no console, apague a chave antiga e crie outra.

## 5. Primeiro deploy

```bash
git clone https://github.com/cauacouto/btc-monitor.git
cd btc-monitor
```

Instale o CLI do Doppler seguindo a seção Ubuntu/Debian de <https://docs.doppler.com/docs/install-cli>.
Depois, ligue o service token a esta pasta. O espaço no começo da linha tira o comando do histórico do
bash, que no Ubuntu já vem com `HISTCONTROL=ignoreboth`:

```bash
 doppler configure set token dp.st.prd.SEU_TOKEN --scope ~/btc-monitor
doppler secrets --only-names     # deve listar DB_USER, DB_PASSWORD, TELEGRAM_..., sem mostrar valores
```

```bash
./scripts/deploy.sh
```

O script confere se os segredos obrigatórios existem, faz `git pull` e sobe tudo com `doppler run`.
O primeiro build leva alguns minutos, porque baixa as dependências do Maven dentro do Docker.

## 6. Conferir

```bash
docker compose -f docker-compose.prod.yml ps          # postgres e kafka "healthy", app "running"
docker compose -f docker-compose.prod.yml logs -f app
```

No log da app devem aparecer, nesta ordem:

1. `Successfully applied 1 migration` (só no primeiro deploy)
2. `janela de BTCUSDT aquecida com 59 candles de 1 min`, uma linha por moeda
3. `preço coletado: ...` a cada 30 s
4. `resumo de AAAA-MM-DD enviado`: na primeira subida chega no Telegram o resumo do dia anterior

Se aparecer `HTTP 451` ao falar com a Binance, o IP foi bloqueado. Cadastre no Doppler
`BINANCE_BASE_URL=https://data-api.binance.vision` e rode o deploy de novo.

## 7. Observabilidade

Traces, métricas e logs da aplicação vão para o OpenTelemetry Collector e de lá para o Jaeger, o
Prometheus e o Loki. O Grafana junta os três. Nada disso tem porta aberta para a internet: abra um
túnel do seu PC para a VM.

```bash
ssh -L 3000:localhost:3000 -L 16686:localhost:16686 ubuntu@IP_DA_VM
```

- **Grafana:** <http://localhost:3000>. Usuário `admin`, senha `GRAFANA_ADMIN_PASSWORD` do Doppler.
  O dashboard *btc-monitor* já vem pronto.
- **Jaeger:** <http://localhost:16686>. Cada coleta é um trace que atravessa o Kafka até o Telegram.

Os alertas de operação (coleta parada, Telegram falhando, IA sem resposta, resumo atrasado, consumidor
Kafka atrasado) chegam pelo bot de `OPS_TELEGRAM_*`. Retenção: métricas 15 dias, logs 7 dias. Os
traces ficam em memória no Jaeger e somem quando o contêiner reinicia.

A stack de observabilidade usa uns 1,5 GB de RAM, dentro da folga da VM de 12 GB.

**Vigia de alertas em produção.** O vigia roda no seu PC, não na VM. Ele usa a porta 3001 para não colidir
com o Grafana de dev:

```bash
ssh -L 3001:localhost:3000 ubuntu@IP_DA_VM
```

1. No Grafana de produção, crie um service account com papel **Viewer**: *Administration → Users and access →
   Service accounts*. Gere um token e cadastre-o no Doppler `prd` como `GRAFANA_VIGIA_TOKEN`. O agente usa
   só esse token, nunca a senha admin.
2. Registre o vigia com `.\scripts\instalar-vigia.ps1 -Ambiente prd`. Ele lê os alertas em `localhost:3001` com a senha
   `GRAFANA_ADMIN_PASSWORD` do Doppler `prd`.

Com o túnel fechado, o vigia não faz nada até reabrir. O agente só investiga pelo Grafana e abre PR; ele
nunca acessa a VM. Detalhes no README, em *Vigia de alertas*.

## 8. Operação

| Tarefa | Comando |
|---|---|
| Atualizar para a última versão da `main` | `./scripts/deploy.sh` |
| Ver logs | `docker compose -f docker-compose.prod.yml logs -f app` |
| Reiniciar a app | `docker compose -f docker-compose.prod.yml restart app` |
| Trocar um segredo | editar no Doppler e rodar `./scripts/deploy.sh` (a app é recriada com o valor novo) |
| Kafka UI | na VM: `docker compose -f docker-compose.prod.yml --profile ui up -d kafka-ui`; no seu PC: `ssh -L 8081:localhost:8081 ubuntu@IP_DA_VM` e abra <http://localhost:8081> |
| Consultar o banco | `docker compose -f docker-compose.prod.yml exec postgres psql -U SEU_DB_USER btc_monitor` |
| Backup do banco | `docker compose -f docker-compose.prod.yml exec -T postgres pg_dump -U SEU_DB_USER btc_monitor > backup-$(date +%F).sql` |

Os contêineres têm `restart: unless-stopped`: voltam sozinhos se a VM reiniciar, com os segredos
que tinham ao serem criados. O Doppler só é chamado no deploy. Os comandos acima não precisam dele.
Os logs do Docker estão limitados a 30 MB por contêiner, e os tópicos do Kafka guardam 7 dias.

## Riscos conhecidos

| Risco | Mitigação |
|---|---|
| A Oracle recupera VM ociosa em conta gratuita | Converter para Pay As You Go, com alerta de orçamento (passo 1.3) |
| Falta de capacidade ARM em São Paulo | Tentar de novo ou trocar o Availability Domain |
| A Binance bloqueia o IP | `BINANCE_BASE_URL=https://data-api.binance.vision` |
| Um provedor de IA tira o modelo do ar | O roteador passa para o próximo, e o resumo sai mesmo sem IA |
| A VM é perdida | Código no GitHub e segredos no Doppler: basta uma VM nova e os passos 3 a 5. O banco guarda só alertas e resumos (backup acima) |
| Alguém com acesso ao Docker da VM | `docker inspect` mostra as variáveis dos contêineres: mantenha a VM só com o seu usuário e a chave SSH só com você |
