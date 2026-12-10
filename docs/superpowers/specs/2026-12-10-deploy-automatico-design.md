# Deploy automático: a VM se atualiza sozinha quando a `main` muda

Data: 2026-12-10 · Branch: `feat/deploy-automatico`

## Por quê

Hoje, depois do merge de um PR, alguém precisa entrar na VM e rodar `./scripts/deploy.sh`.
O objetivo é que **todo merge na `main` com CI verde chegue sozinho à produção**, sem passo manual.

## Metas

- Commit novo na `main` com os 4 gates do CI verdes está no ar em até ~2 min depois do CI terminar
  (mais o tempo do build na VM).
- Cada deploy, com sucesso ou falha, gera um aviso no bot de ops (@crydevbot, `OPS_TELEGRAM_*`).
- O `./scripts/deploy.sh` manual continua funcionando como hoje.

## Fora do escopo

- Rollback automático. Se o deploy falhar, a versão anterior continua rodando (ver "Falhas").
- Buildar a imagem no Actions e publicar no GHCR (fica para depois e combina com este desenho).
- Deploy de outras branches, aprovação manual e janelas de deploy.

## Anti-metas (seria fracasso mesmo funcionando)

- O GitHub ganhar qualquer acesso à VM: nenhuma chave SSH, token ou webhook de entrada.
- Subir um commit com CI vermelho, pendente ou incompleto.
- Mandar mensagem pelo bot de produção (@Cryptooiabot) ou no canal CryptoPulse. O script só usa
  `OPS_TELEGRAM_*` e nunca lê `TELEGRAM_BOT_TOKEN`.
- Insistir num commit que já falhou e avisar a cada 2 minutos.
- Segredo em arquivo na VM ou no repositório.

## Restrições

- Custo zero, Python 3 da VM só com biblioteca padrão (como o vigia), em pt-BR.
- Repositório público, então a API do GitHub responde sem token. O limite é de 60 req/h por IP, e
  só se consulta a API quando há commit novo.
- Segredos pelo Doppler (`doppler run`) com o service token de `prd` já ligado à pasta do repo.
- Nenhuma porta nova. A porta 22 pode, opcionalmente, ficar liberada só para o IP de quem administra.

## Abordagens consideradas

| | Como | Troca |
|---|---|---|
| A | Job no Actions depois do CI verde, entrando na VM por SSH | Rápido e visível no Actions, mas a chave SSH da produção fica no GitHub e a 22 fica aberta para o mundo |
| **B (escolhida)** | Timer na VM confere a `main` a cada 2 min e faz o deploy se o CI do commit estiver verde | O GitHub não tem acesso nenhum à VM. Custa até 2 min de atraso e o log fica na VM, com o resumo no Telegram de ops |
| C | Imagem ARM buildada no Actions → GHCR | Não é alternativa, é complemento de A ou B. Fica para depois |

Escolhida pelo usuário em 2026-12-10: **B**, pelo mesmo princípio do vigia de "nada de fora age na VM".

## Desenho

### Peças

- `scripts/deploy_automatico.py`: uma rodada de verificação e, se for o caso, de deploy. Roda
  sob `doppler run` para ler `OPS_TELEGRAM_*`.
- `scripts/test_deploy_automatico.py`: testes unitários (`unittest`). O CI já roda
  `scripts/test_*.py` no job de Lint.
- `deploy/systemd/btc-monitor-deploy.service` (oneshot) e `.timer` (`OnBootSec=2min`,
  `OnUnitActiveSec=2min`), rodando com o usuário `ubuntu` na pasta do repositório.
- `scripts/instalar-deploy-automatico.sh`: copia as units, `daemon-reload`, `enable --now` no timer.
- Mudança no `scripts/deploy.sh`: aceita um SHA opcional e usa trava (`flock`).
- Documentação: nova seção em `docs/deploy-oracle.md` e menção no README.

### Uma rodada

1. `git fetch origin main`. Se `origin/main` == `HEAD` (o que está no ar), termina em silêncio.
   Não toca a API.
2. Se o SHA novo já está no arquivo de estado como `falhou` ou `ci_vermelho`, termina em silêncio.
3. Consulta `GET /repos/cauacouto/btc-monitor/commits/{sha}/check-runs` (sem token).
   - Exige os **4 checks pelo nome**: `Lint (Checkstyle)`, `Testes unitários e cobertura`,
     `Integração (Postgres + Kafka)` e `Segurança (Trivy)`. Os nomes ficam numa constante,
     e se mudarem no `ci.yml` o deploy para por "check ausente", nunca passa direto.
   - Algum faltando ou ainda rodando: termina e tenta na próxima rodada. Se o commit continuar
     sem CI completo por mais de 60 min, avisa uma vez no ops.
   - Algum com conclusão diferente de `success`: grava `ci_vermelho`, avisa uma vez e não faz deploy.
   - Erro de rede ou 403 de limite da API: loga e tenta na próxima rodada, sem aviso.
4. Roda `./scripts/deploy.sh <sha>`, com saída gravada num log de deploy.
5. Confere a saúde da app em até 3 min: o contêiner `app` está `running`, sem reinício nesse intervalo,
   e o log da app desde o início do deploy tem `preço coletado`.
6. Grava o resultado no estado e avisa no ops:
   - ✅ `deploy <sha curto> no ar`, com o título do commit e a duração;
   - ❌ `deploy <sha curto> falhou`, com a etapa (build, subida, saúde) e as últimas linhas do log.

Se houver vários commits novos de uma vez, vai direto ao último que estiver verde. Não sobe um por um.

### `deploy.sh`

- `./scripts/deploy.sh` sem argumento: igual a hoje (`git pull --ff-only`).
- `./scripts/deploy.sh <sha>`: `git fetch` + `git merge --ff-only <sha>`. Assim o deploy sobe
  **exatamente** o commit cujo CI foi conferido, mesmo que outro merge tenha entrado nesse meio-tempo.
- Trava com `flock` num arquivo de lock. Deploy manual e deploy automático nunca rodam ao mesmo tempo:
  quem chega depois espera.

### Falhas

- Se o build da imagem falha, o `compose up --build` não recria nada e a versão anterior continua no ar.
- Se a app sobe e não fica saudável, avisa no ops e a versão nova fica rodando. Rollback manual:
  `git checkout <sha anterior>`, rodar `docker compose ... up -d --build` e voltar à `main` quando
  sair a correção (documentar).
- O commit que falhou não é repetido. O próximo merge na `main` dispara uma tentativa nova, e também
  dá para rodar o `deploy.sh` à mão.
- `git merge --ff-only` falhou (alguém mexeu no repo da VM): marca `falhou` e avisa. Exige correção manual.

### Estado

O arquivo JSON fica fora do repo (`~/.local/state/btc-monitor/deploy.json`), com o último SHA visto por
resultado e o histórico curto, limitado a umas 50 entradas. Não guarda nenhum segredo.

### Testes

Unitários, com a API do GitHub, o git, o docker e o Telegram falsos:

- regras dos checks (os 4 verdes, um pendente, um vermelho, um ausente, nome trocado);
- "nada novo não chama a API";
- não repete commit já falho;
- aviso só no ops e nunca com `TELEGRAM_BOT_TOKEN`;
- montagem das mensagens.

Seguindo a preferência do projeto, nenhum teste manda mensagem ao Telegram real (servidor falso).

## Decisões deixadas a quem implementar

- Estrutura interna do script e reaproveitamento de funções do `vigia_alertas.py` (ex.: `enviar_telegram`),
  copiando ou extraindo para um módulo comum.
- Formato exato das mensagens de ops, curtas e em pt-BR.
- Como ler o "sem reinício" (`docker inspect` com `RestartCount`/`StartedAt`).
