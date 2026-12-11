# Deploy na Oracle Cloud (Always Free)

Roda tudo (app, Kafka, Postgres e a observabilidade) numa VM ARM gratuita da Oracle, com
`docker compose` no **modo completo**. Nenhuma porta fica aberta para a internet além do SSH: a
aplicação só faz conexões de saída (Binance, Telegram e provedores de IA).

Para um teste de poucos meses sem CNPJ, há também o [deploy na AWS](deploy-aws.md), no modo enxuto
(sem observabilidade, numa VM de 2 GB).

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
3. **Não converta a conta para Pay As You Go.** Sem o upgrade, a conta fica só no Free Tier e não tem
   como gerar cobrança no cartão. Nos primeiros 30 dias vem um crédito de teste: um recurso pago criado
   por engano gasta esse crédito, não o cartão, e é desligado quando o teste acaba.
4. **No Brasil, o cadastro pode mostrar só "Customer type: Corporate"** e pedir CNPJ, sem a opção de
   pessoa física (há relatos recentes disso no fórum da Oracle). Use dados reais: o CNPJ de uma empresa
   que autorize, já que a conta passa a ser dela, ou peça ajuda no chat da página de cadastro. Sem
   cobrança, não há nota nem despesa no nome da empresa.

**VM ociosa:** a Oracle pode parar uma VM gratuita que passe 7 dias com CPU (percentil 95), rede **e**
memória abaixo de 20%. A memória conta nas VMs A1, que é o caso daqui. Esta stack ocupa uns 3 a 4 GB o
tempo todo, então numa VM de 8 GB a memória fica entre 40 e 50% e a VM não é considerada ociosa. Por isso
a VM do passo 2 tem 8 GB, e não mais. Antes de parar, a Oracle avisa por e-mail; uma VM parada pode ser
religada.

## 2. VM

Compute → Instances → **Create instance**:

| Campo | Valor |
|---|---|
| Image | Canonical Ubuntu 24.04 (a versão **aarch64**) |
| Shape | `VM.Standard.A1.Flex`, **2 OCPU e 8 GB** (o gratuito vai até 4 OCPU e 24 GB no total; com mais memória o uso cai para perto de 20% e a VM corre o risco de ser considerada ociosa) |
| Boot volume | o padrão (~47 GB); o gratuito vai até 200 GB no total |
| Rede | VCN padrão, sub-rede pública, com IP público |
| SSH | gere ou envie sua chave pública e guarde a privada |

"Out of capacity": falta de máquina ARM em São Paulo é comum. Tente de novo mais tarde ou troque o
Availability Domain.

**Não adicione regras de entrada** na Security List: a padrão libera só a porta 22, e é tudo que precisa.

**Só crie o que estiver marcado como "Always Free-eligible".** Nada de load balancer, banco gerenciado
ou IP público reservado extra: é isso que gastaria o crédito do teste.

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
   | `TELEGRAM_CHAT_ID` | sim | id do canal público que recebe alertas e resumo (aqui, o CryptoPulse); o bot de produção precisa ser admin dele |
   | `GROQ_API_KEY` | não | <https://console.groq.com/keys> |
   | `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_TOKEN` | não | segundo provedor de IA |
   | `OPENROUTER_API_KEY` | não | terceiro provedor de IA |
   | `GROQ_MODELO`, `CLOUDFLARE_MODELO`, `OPENROUTER_MODELO` | não | só para trocar o modelo padrão |
   | `BINANCE_BASE_URL` | não | só se a Binance bloquear o IP |
   | `COMPOSE_PROFILES` | sim, aqui | `observabilidade`: liga o modo completo (Collector, Jaeger, Prometheus, Loki e Grafana). Sem ele, o compose sobe no modo enxuto |
   | `OTEL_ATIVO` | sim, aqui | `true`: a app manda traces, métricas e logs para o Collector |
   | `APP_MEM_LIMIT` | sim, aqui | `768m` (o enxuto usa 640m) |
   | `KAFKA_HEAP_OPTS` | sim, aqui | `-Xms256m -Xmx512m` (o enxuto usa 128m/256m) |
   | `GRAFANA_ADMIN_PASSWORD` | sim, aqui | senha do usuário `admin` do Grafana: `openssl rand -base64 24`. O `deploy.sh` só exige com `COMPOSE_PROFILES=observabilidade` |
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

Só no **modo completo** (as quatro variáveis do passo 4: `COMPOSE_PROFILES`, `OTEL_ATIVO`,
`APP_MEM_LIMIT` e `KAFKA_HEAP_OPTS`). Traces, métricas e logs da aplicação vão para o OpenTelemetry
Collector e de lá para o Jaeger, o Prometheus e o Loki. O Grafana junta os três. Nada disso tem porta
aberta para a internet: abra um túnel do seu PC para a VM.

Para voltar ao modo enxuto, apague as quatro variáveis do Doppler, rode o deploy e desligue o que sobrou:
`docker compose -f docker-compose.prod.yml --profile observabilidade stop otel-collector jaeger prometheus loki grafana`.

```bash
ssh -L 3000:localhost:3000 -L 16686:localhost:16686 ubuntu@IP_DA_VM
```

- **Grafana:** <http://localhost:3000>. Usuário `admin`, senha `GRAFANA_ADMIN_PASSWORD` do Doppler.
  O dashboard *btc-monitor* já vem pronto.
- **Jaeger:** <http://localhost:16686>. Cada coleta é um trace que atravessa o Kafka até o Telegram.

Os alertas de operação (coleta parada, Telegram falhando, IA sem resposta, resumo atrasado, consumidor
Kafka atrasado) chegam pelo bot de `OPS_TELEGRAM_*`. Retenção: métricas 15 dias, logs 7 dias. Os
traces ficam em memória no Jaeger e somem quando o contêiner reinicia.

A stack de observabilidade usa uns 1,5 GB de RAM, dentro da folga da VM de 8 GB.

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
| Atualizar para a última versão da `main` | automático depois de cada merge com CI verde (seção 9); à mão: `./scripts/deploy.sh` |
| Ver logs | `docker compose -f docker-compose.prod.yml logs -f app` |
| Reiniciar a app | `docker compose -f docker-compose.prod.yml restart app` |
| Trocar um segredo | editar no Doppler e rodar `./scripts/deploy.sh` (a app é recriada com o valor novo) |
| Kafka UI | na VM: `docker compose -f docker-compose.prod.yml --profile ui up -d kafka-ui`; no seu PC: `ssh -L 8081:localhost:8081 ubuntu@IP_DA_VM` e abra <http://localhost:8081> |
| Consultar o banco | `docker compose -f docker-compose.prod.yml exec postgres psql -U SEU_DB_USER btc_monitor` |
| Backup do banco | `docker compose -f docker-compose.prod.yml exec -T postgres pg_dump -U SEU_DB_USER btc_monitor > backup-$(date +%F).sql` |

Os contêineres têm `restart: unless-stopped`: voltam sozinhos se a VM reiniciar, com os segredos
que tinham ao serem criados. O Doppler só é chamado no deploy. Os comandos acima não precisam dele.
Os logs do Docker estão limitados a 30 MB por contêiner, e os tópicos do Kafka guardam 7 dias.

## 9. Deploy automático

Depois do primeiro deploy, a VM passa a se atualizar sozinha: todo merge na `main` com os 4 checks do
CI verdes entra no ar, sem você entrar na VM. O GitHub não ganha acesso nenhum à VM, é ela que pergunta.

1. Um timer do systemd roda `scripts/deploy_automatico.py` a cada 2 minutos.
2. O script faz `git fetch`. Se a `main` não mudou desde o último deploy, para ali.
3. Se mudou, consulta na API pública do GitHub os checks daquele commit: *Lint*, *Testes*, *Integração*
   e *Segurança*. Com algum rodando, espera a próxima rodada. Com algum vermelho, não sobe e avisa.
4. Com os 4 verdes, roda `./scripts/deploy.sh <sha>`, que sobe exatamente aquele commit, e espera até
   3 minutos a app ficar saudável (contêiner rodando, sem reiniciar, com `preço coletado` no log).
5. Avisa no bot de ops (`OPS_TELEGRAM_*`): ✅ no ar, ❌ falhou (com o fim do log), ⛔ CI vermelho ou
   ⏳ CI incompleto há 1 hora. O script nunca usa o bot de produção nem posta no canal.

**Ligar** (uma vez, na pasta do repo, depois do passo 5):

```bash
./scripts/instalar-deploy-automatico.sh
```

O instalador grava as units de `deploy/systemd/` em `/etc/systemd/system` (pede `sudo`) e liga o timer.
A primeira rodada sobe a `main` atual, o que não muda nada se ela já estiver no ar, e manda o ✅ no bot de ops.

| Tarefa | Comando |
|---|---|
| Ver se o timer está ativo | `systemctl list-timers btc-monitor-deploy.timer` |
| Ver as rodadas | `journalctl -u btc-monitor-deploy -f` |
| Saída do último deploy | `~/.local/state/btc-monitor/deploy-saida.log` |
| Estado (o que está no ar, o que falhou) | `~/.local/state/btc-monitor/deploy.json` |
| Pausar (vale também depois de reiniciar a VM) / religar | `sudo systemctl disable --now btc-monitor-deploy.timer` / `sudo systemctl enable --now btc-monitor-deploy.timer` |
| Atualizar as units (quando `deploy/systemd/*` mudar) | rodar `./scripts/instalar-deploy-automatico.sh` de novo: o deploy só atualiza o código, não as units |

**Quando falha:** se o build quebra, a versão anterior continua no ar. Se a app nova sobe mas não fica
saudável, ela fica rodando e você recebe o ❌ com o motivo. Se o deploy passa de 40 minutos, ele é
interrompido e o aviso diz que o estado é incerto (confira com `docker compose ps`). Um commit que falhou
não é tentado de novo: o próximo merge dispara outra tentativa, ou rode `./scripts/deploy.sh` à mão.
Se o `git fetch`, a API do GitHub ou o próprio script falharem por 1 hora seguida, chega um ⚠️ no ops, e
um 🔁 quando voltar.

Rode o `deploy.sh` sempre com o seu usuário, nunca com `sudo`: o script recusa root, porque arquivos do
`.git` com dono root quebrariam o deploy automático.

**Voltar para uma versão anterior:**

```bash
sudo systemctl disable --now btc-monitor-deploy.timer   # senão o próximo merge desfaz a volta
# espera terminar uma rodada que já esteja em andamento
while systemctl is-active -q btc-monitor-deploy.service; do sleep 5; done
git checkout <sha que funcionava>
doppler run -- flock .git/deploy.lock docker compose -f docker-compose.prod.yml up -d --build
# quando a correção entrar na main:
git checkout main && sudo systemctl enable --now btc-monitor-deploy.timer
```

**Carga:** uma rodada sem novidade é um `git fetch` e um processo Python de menos de 1 segundo, então a
app não sente. O que pesa é o build de cada deploy, que ocupa os 2 núcleos por alguns minutos. A app
segue rodando enquanto isso, e o `deploy.sh` apaga o cache de build com mais de 7 dias.

## Riscos conhecidos

| Risco | Mitigação |
|---|---|
| A Oracle para a VM por ociosidade | A VM tem 8 GB para a memória ficar acima de 20% (passo 1). Se mesmo assim chegar o e-mail de aviso, confira o uso de memória no Grafana e religue a VM se ela for parada |
| Cobrança no cartão | Não fazer o upgrade para Pay As You Go (passo 1.3) e só criar recursos "Always Free-eligible" |
| Cadastro no Brasil só aceita empresa (CNPJ) | Usar o CNPJ real de uma empresa que autorize, ou o chat da Oracle (passo 1.4) |
| Falta de capacidade ARM em São Paulo | Tentar de novo ou trocar o Availability Domain |
| A Binance bloqueia o IP | `BINANCE_BASE_URL=https://data-api.binance.vision` |
| Um provedor de IA tira o modelo do ar | O roteador passa para o próximo, e o resumo sai mesmo sem IA |
| A VM é perdida | Código no GitHub e segredos no Doppler: basta uma VM nova e os passos 3 a 5. O banco guarda só alertas e resumos (backup acima) |
| Porta 22 aberta para qualquer IP | Opcional: na Security List, troque a origem da regra da porta 22 de `0.0.0.0/0` para o seu IP (`/32`). O deploy automático não precisa dela. Se o seu IP mudar e você ficar de fora, entre pelo *Cloud Shell* ou pela *Console Connection* da Oracle |
| Um merge quebra a produção | O deploy automático só sobe commit com os 4 checks verdes, confere a saúde da app e avisa no ops. Para voltar atrás, veja a seção 9 |
| Alguém com acesso ao Docker da VM | `docker inspect` mostra as variáveis dos contêineres: mantenha a VM só com o seu usuário e a chave SSH só com você |
