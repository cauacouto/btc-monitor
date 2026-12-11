# Deploy na AWS (plano gratuito, modo enxuto)

Teste de alguns meses com o crédito do plano gratuito da AWS. Não precisa de CNPJ, e **não há
cobrança no cartão**: no *Free plan*, tudo sai do crédito, e quando ele acaba (ou passam 6 meses) a
conta é encerrada, a menos que você faça upgrade. Se o canal não pegar, é só deixar acabar.

Roda numa **t4g.small** (ARM, 2 vCPU, 2 GB) no **modo enxuto** do `docker-compose.prod.yml`: só app,
Kafka e Postgres, sem a stack de observabilidade. Nenhuma porta aberta além do SSH.

```
EC2 t4g.small (Ubuntu 24.04 arm64, Irlanda) + 2 GB de swap
└── docker compose (docker-compose.prod.yml, modo enxuto)
    ├── app        ← 640 MB (heap ~384 MB), segredos do Doppler
    ├── kafka      ← heap 256 MB, só rede interna
    └── postgres   ← só rede interna, dados em volume
```

## Quanto dura o crédito

Preços sob demanda na Irlanda (eu-west-1), da tabela pública da AWS em 2026-12-10:

| Item | Preço | Por mês (730 h) |
|---|---|---|
| t4g.small | US$ 0,0184/h | US$ 13,43 |
| Disco gp3 30 GB | US$ 0,088/GB-mês | US$ 2,64 |
| IPv4 público | US$ 0,005/h | US$ 3,65 |
| **Total** | | **~US$ 20** |

Com US$ 100 de crédito, uns **5 meses**. Com os US$ 200 (os outros US$ 100 vêm de tarefas na console),
chega ao limite de **6 meses** do plano. A stack completa precisaria de uma VM de 8 GB
(m7i-flex.large), várias vezes mais cara por hora, e o crédito acabaria em poucos meses.

### Por que a Irlanda

| Região | Por mês | Com US$ 100 |
|---|---|---|
| **Irlanda (eu-west-1)** | **~US$ 19,72** | **~5,1 meses** |
| Frankfurt (eu-central-1) | ~US$ 20,52 | ~4,9 meses |
| São Paulo (sa-east-1) | ~US$ 27,77 | ~3,6 meses |
| EUA (us-east-1) | ~US$ 18,31 | não usar: a Binance bloqueia IPs dos EUA (HTTP 451) |

A distância não pesa: ninguém acessa a VM. Ela consulta a Binance a cada 30 s e envia mensagens ao
Telegram, e 100–200 ms a mais por requisição não aparecem para quem está no canal. Os horários das
mensagens continuam em Brasília, porque o app usa relógio UTC e converte para `America/Sao_Paulo`. A
única diferença que você nota é o `ssh` um pouco mais lento.

## 1. Conta

1. Crie a conta em <https://aws.amazon.com/free/>. **Escolha "Free plan", não "Paid plan".** É o Free
   plan que garante que nada vai para o cartão.
2. Quem já teve conta na AWS não recebe crédito: use uma conta nova de verdade.
3. No canto superior direito da console, região **Europe (Ireland) eu-west-1**. Não use regiões
   dos EUA: a Binance bloqueia esses IPs.
4. Em **Billing and Cost Management → Credits** você vê quanto sobra. As tarefas que dão mais crédito
   (como criar um orçamento em *Budgets*) aparecem na página inicial da console.

## 2. VM

EC2 → **Launch instance**:

| Campo | Valor |
|---|---|
| Name | `btc-monitor` |
| AMI | **Ubuntu Server LTS** (24.04 ou 26.04), arquitetura **64-bit (Arm)** |
| Instance type | **t4g.small** |
| Key pair | crie uma (ED25519, formato `.pem`) e guarde o arquivo |
| Network → Security group | só **SSH (22)**, origem **My IP**; HTTP/HTTPS desmarcados |
| Storage | **30 GiB gp3**, com 3000 IOPS e 125 MiB/s (o padrão, que já vem no preço) |
| Advanced details → Credit specification | **Standard** ("Padrão" na console em português; veja abaixo) |
| Advanced details → User data | o script da seção 3 |

**A t4g.small não aparece ou aparece bloqueada** ("The architecture (x86_64) of the selected AMI is
not supported")? A AMI está em x86. A lista de tipos depende da arquitetura da imagem: troque a AMI
para **64-bit (Arm)**. Confira também a região: na Irlanda a t4g.small custa US$ 0,0184/h, e
US$ 0,0168/h é o preço dos EUA.

**Credit specification: Standard.** As t4g acumulam créditos de CPU e, no modo *Unlimited* (o padrão),
quando o crédito de CPU acaba a AWS cobra o excesso. No *Standard*, a VM só fica mais lenta. A app usa
pouca CPU, e o build do deploy cabe nos créditos acumulados.

**30 GB de disco:** as imagens Docker (Java, Kafka, Postgres e o cache do Maven do build) somadas ao
sistema e ao swap não cabem nos 8 GB que vêm por padrão.

Não precisa de Elastic IP: o IPv4 público automático basta. Ele muda se você parar e ligar a VM; nesse
caso, use o novo no `ssh`.

## 3. Preparar a VM (User data)

Cole este script em **Advanced details → User data**, como texto, sem marcar "já está codificado em
base64". A VM o executa como root uma única vez, no primeiro boot: instala Docker, swap e o CLI do
Doppler. Não ponha segredos aqui, porque o User data fica visível na console.

```bash
#!/bin/bash
set -eux
# o cloud-init roda sem HOME, e o instalador do Doppler precisa dele
export HOME=/root
# Docker + compose (script oficial)
curl -fsSL https://get.docker.com | sh
usermod -aG docker ubuntu
# 2 GB de swap: o build do deploy (Maven dentro do Docker) não cabe só nos 2 GB de RAM
fallocate -l 2G /swapfile
chmod 600 /swapfile
mkswap /swapfile
swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab
# CLI do Doppler (o token se configura depois, à mão)
curl -Ls --tlsv1.2 --proto "=https" --retry 3 https://cli.doppler.com/install.sh | sh
```

No Windows, guarde a chave em `%USERPROFILE%\.ssh\btc-monitor.pem` e deixe só o seu usuário ler o
arquivo. Sem isso, o `ssh` recusa a chave com "UNPROTECTED PRIVATE KEY FILE":

```powershell
icacls "$env:USERPROFILE\.ssh\btc-monitor.pem" /inheritance:r /grant:r "$($env:USERNAME):R"
```

Uns 3 minutos depois de a VM ficar *Running*, confira:

```bash
ssh -i ~/.ssh/btc-monitor.pem ubuntu@IP_DA_VM

cloud-init status                        # "status: done"
docker compose version
doppler --version
swapon --show                            # /swapfile 2G
curl -s -o /dev/null -w '%{http_code}\n' 'https://api.binance.com/api/v3/ticker/price?symbol=BTCUSDT'   # 200
```

Com `status: error`, veja o motivo em `sudo tail -n 40 /var/log/cloud-init-output.log` e rode à mão
o comando que falhou, com `sudo` na frente.

O Ubuntu da AWS já vem com `unattended-upgrades` ligado.

## 4. Segredos, primeiro deploy e conferência

Iguais aos passos 4, 5 e 6 de [deploy-oracle.md](deploy-oracle.md#4-segredos-no-doppler), com duas
diferenças: o CLI do Doppler já veio do User data (pule a instalação), e **no modo enxuto não se
cadastra nada a mais**. Sem `COMPOSE_PROFILES`, o compose sobe só
app, Kafka e Postgres, e o `deploy.sh` não exige `GRAFANA_ADMIN_PASSWORD`.

Na primeira subida, confira a memória:

```bash
free -m                                  # "available" deve sobrar algumas centenas de MB
docker stats --no-stream                 # app abaixo de 640 MiB
```

## 5. Deploy automático

Igual ao passo 9 de [deploy-oracle.md](deploy-oracle.md#9-deploy-automático): rode uma vez
`./scripts/instalar-deploy-automatico.sh`. Cada merge na `main` com CI verde sobe sozinho, e o
resultado chega no bot de ops.

## 6. Observabilidade no Grafana Cloud (opcional)

Grafana, Prometheus, Loki e Jaeger não cabem nos 2 GB. Em vez deles, o app manda traces, métricas e
logs em OTLP direto ao **Grafana Cloud**, no plano Free (sem cartão). A conta nova começa com 14 dias de
teste do plano pago e volta sozinha para o Free depois. Na VM não sobe nada a mais, e nenhuma porta
abre.

1. Crie a conta em <https://grafana.com/auth/sign-up>.
2. No Grafana: **Connections → Add new connection → OpenTelemetry (OTLP) → View connection details**.
   Copie o endpoint (termina em `/otlp`) e gere um token.
3. No Doppler `prd`, cadastre os valores sem aspas e sem o nome da variável na frente:

   | Nome | Valor |
   |---|---|
   | `GRAFANA_OTLP_ENDPOINT` | `https://otlp-gateway-prod-....grafana.net/otlp` |
   | `GRAFANA_OTLP_AUTH` | `Basic ...` (o valor do header `Authorization`) |
   | `OTEL_ATIVO` | `true` |

4. O próximo deploy aplica (ou rode `./scripts/deploy.sh` na VM). Em uns 2 minutos os dados aparecem em
   **Explore**: métricas no Prometheus do Grafana Cloud (`btc_coletas_total`, `btc_preco`...), logs no Loki
   (`{service_name="bc-monitor"}`) e traces no Tempo.

O token do bot nunca vai junto: a URL do Telegram é mascarada nos spans (`/bot***/...`). Para desligar,
`OTEL_ATIVO=false` no Doppler e um deploy.

## O que fica de fora no modo enxuto

- **Grafana, Jaeger, Prometheus e Loki na VM**, e com eles os alertas de operação do Grafana e o vigia
  de alertas. O deploy automático continua avisando no bot de ops, inclusive se ficar parado por 1 hora.
  Gráficos e logs ficam no Grafana Cloud (seção 6), se ligado.
- Sem o Grafana Cloud, os logs ficam só no Docker: `docker compose -f docker-compose.prod.yml logs -f app`.

Para ligar tudo de novo numa VM maior, veja "Modo completo" em [deploy-oracle.md](deploy-oracle.md#7-observabilidade).

## Encerrar

- **Deixar acabar:** sem upgrade, a conta é encerrada quando o crédito acaba ou em 6 meses.
- **Antes disso:** EC2 → a instância → **Terminate**. O disco raiz é apagado junto (padrão da AWS).
  Se quiser guardar os alertas e resumos, faça antes o backup do banco (seção 8 de deploy-oracle.md).

## Riscos conhecidos

| Risco | Mitigação |
|---|---|
| O crédito acaba e o bot sai do ar de repente | Acompanhar em *Billing → Credits*; ~US$ 20 por mês |
| Fazer upgrade para "Paid plan" sem querer | Não fazer: é o upgrade que liga a cobrança no cartão |
| Memória apertada (2 GB) | Heaps reduzidos, swap de 2 GB e `docker stats` na primeira subida |
| Build do deploy lento no ARM com pouca RAM | Usa swap; o deploy automático espera até 40 min |
| CPU cobrada no modo Unlimited | *Credit specification: Standard* |
| O IP muda ao parar e ligar a VM | Usar o IP novo no `ssh`; a porta 22 só aceita o seu IP (atualize o security group se o seu IP mudar) |
