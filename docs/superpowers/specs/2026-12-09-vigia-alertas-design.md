# Vigia de alertas: agente que investiga alertas de operação e abre PR

Data: 2026-12-09 · Branch: `feat/vigia-alertas` (sai de `feat/fase-8-observabilidade`)

## Por quê

Os alertas de operação do Grafana (fase 8) chegam no bot de dev do Telegram. Hoje alguém
precisa abrir Grafana, logs e código para descobrir a causa. O objetivo é que, quando um
alerta disparar, um agente investigue sozinho e, se houver correção de código, abra um PR —
para a pessoa só revisar e mergear.

## Metas

- Pegar cada alerta novo (dev local ou produção via túnel) em até ~5 minutos.
- Investigar com métricas, logs, traces e código; corrigir numa branch, rodar os testes e abrir PR.
- Sempre mandar o diagnóstico no bot de dev: com link do PR, ou dizendo por que não há PR.

## Fora do escopo

- Rodar na VM ou em nuvem (exigiria chave paga da API do Claude).
- Reagir em tempo real (webhook) — 5 minutos de atraso é aceitável.
- Corrigir infraestrutura sozinho (reiniciar contêiner, subir app, mexer na VM).

## Anti-metas (seria fracasso mesmo funcionando)

- Push na `main`, merge de PR, force push, ou qualquer ação na VM de produção.
- Mandar mensagem pelo bot de produção (@Cryptooiabot) ou ao chat dos alertas de mercado.
- Gastar uso do plano quando não há alerta; tratar o mesmo alerta várias vezes.
- Segredo em arquivo do repo ou no estado local.
- PR "cosmético" para um alerta cuja causa não é código (ex.: app desligado).

## Restrições

- Custo zero: usa o Claude Code já logado no PC (`claude -p`), `gh` (grátis), Python 3.12 só com biblioteca padrão.
- Segredos pelo Doppler (`doppler run --config dev|prd`), nunca no disco.
- Grafana de produção só em `127.0.0.1:3000` na VM → acesso pelo túnel `ssh -L 3000:localhost:3000`.
  Prometheus e Loki são lidos pelo proxy de datasource do Grafana (`/api/datasources/proxy/uid/...`),
  então um túnel basta.
- Código, nomes e mensagens em pt-BR.

## Abordagens consideradas

1. **Script agendado no Windows chama `claude -p` para alerta novo — escolhida.** Não precisa de
   sessão aberta, não gasta nada sem alerta, funciona igual em dev e produção (só muda a URL).
   Custo: até 5 min de atraso e um script a manter.
2. Webhook do Grafana para o PC: imediato, mas o Grafana da VM não alcança o PC sem túnel reverso
   permanente. Descartada.
3. Sessão do Claude Code aberta vigiando: zero código, mas morre quando a sessão fecha. Descartada.

## Desenho

**`scripts/vigia_alertas.py`** (stdlib), executado a cada 5 min:

1. Lê `GRAFANA_URL` (padrão `http://127.0.0.1:3000`), `GRAFANA_USUARIO`/`GRAFANA_SENHA`
   (padrão `admin`/`GRAFANA_ADMIN_PASSWORD` do ambiente; em dev, `admin`/`admin`), `VIGIA_AMBIENTE` (`dev`|`prd`).
2. `GET /api/alertmanager/grafana/api/v2/alerts?active=true&silenced=false&inhibited=false`.
   Grafana fora do ar (túnel fechado, stack parada) → registra no log e sai, sem aviso.
3. Chave de cada disparo = `fingerprint + startsAt`. O mesmo alerta que resolve e volta é um disparo novo.
   Estado em `%LOCALAPPDATA%\btc-monitor\vigia\estado.json` (fora do repo).
4. Trava (`vigia.lock`): se uma investigação anterior ainda roda, sai. Um disparo por execução,
   o resto fica para a próxima.
5. Para o disparo novo: `git fetch`, cria worktree em `%LOCALAPPDATA%\btc-monitor\vigia\trabalho\<id>`
   a partir de `origin/main`, branch `fix/alerta-<uid>-<AAAAMMDD-HHMM>`.
6. Roda `claude -p` no worktree com o prompt de `scripts/vigia-alertas.prompt.md` + o JSON do alerta,
   `--max-turns` limitado, `--output-format json`, ferramentas liberadas só as necessárias
   (leitura/edição de arquivos, `curl` ao Grafana local, `docker logs/ps`, `mvnw test`, `git`, `gh pr create`).
   Tempo máximo de 30 min.
7. O agente termina com uma linha JSON: `{"causa": "...", "acao": "pr"|"sem_pr", "pr": "url"|null, "proximo_passo": "..."}`.
8. O script manda no bot de dev (`OPS_TELEGRAM_BOT_TOKEN`/`OPS_TELEGRAM_CHAT_ID`):
   `🔎 <alerta> (<ambiente>)` + causa + link do PR ou o próximo passo para a pessoa. Marca o disparo
   como tratado (mesmo se o agente falhar — aí a mensagem diz que falhou e onde está o log).
9. Remove o worktree quando não houve PR; mantém quando houve (até o merge).

**`scripts/vigia-alertas.prompt.md`** — instruções do agente: como consultar Prometheus/Loki/Jaeger
pelo Grafana, ler código, regras da casa (pt-BR, commit com e-mail noreply, um commit, testes verdes
antes do PR), e as anti-metas acima como proibições explícitas. Se a causa não for código, não commita.

**`scripts/instalar-vigia.ps1`** — registra a tarefa no Agendador do Windows (a cada 5 min, só com
usuário logado), executando `doppler run --project cryptobot --config <dev|prd> -- python scripts\vigia_alertas.py`.
Parâmetro `-Ambiente dev|prd`; `-Remover` desinstala.

**Testes** (`scripts/test_vigia_alertas.py`, unittest): seleção de disparos novos, deduplicação,
trava, montagem da mensagem, leitura da saída do agente (inclusive saída quebrada). Grafana, Telegram,
git e `claude` são falsos — nenhum teste manda mensagem real ao Telegram.

## Pré-requisitos da pessoa

- Instalar e logar o `gh` (`winget install GitHub.cli`, `gh auth login`).
- Para produção: túnel SSH aberto e `GRAFANA_ADMIN_PASSWORD` no Doppler `prd` (já existe).

## Decisões tomadas no desenho (conferir)

- Worktree sempre a partir de `origin/main` (o que está em produção), mesmo em dev.
- Se já existe PR aberto para a mesma regra (`gh pr list --head fix/alerta-<uid>`), o agente não abre outro:
  investiga, e a mensagem aponta para o PR existente.

## Deixado para quem implementar

- Lista exata de `--allowedTools` e o valor de `--max-turns`.
- Formato do log local (arquivo por disparo ao lado do estado).
