# Deploy automático — Plano de implementação

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** a VM de produção sobe sozinha cada commit novo da `main` cujos 4 checks do CI estão verdes e avisa o resultado no bot de ops.

**Architecture:** um timer systemd na VM roda `scripts/deploy_automatico.py` a cada 2 min, sob `doppler run`. O script faz `git fetch` e compara `origin/main` com o último SHA que subiu (no arquivo de estado). Quando há commit novo, consulta os check-runs na API pública do GitHub e, se os 4 estiverem verdes, roda `scripts/deploy.sh <sha>`, confere a saúde da app e avisa pelo `OPS_TELEGRAM_*`. O `deploy.sh` ganha SHA opcional e trava `flock`.

**Tech Stack:** Python 3 (só biblioteca padrão, `unittest`), POSIX sh, systemd, Docker Compose, Doppler CLI.

**Spec:** `docs/superpowers/specs/2026-12-10-deploy-automatico-design.md`

## Global Constraints

- Python só com biblioteca padrão; código, nomes, logs e mensagens em pt-BR.
- Checks exigidos, pelo nome exato: `Lint (Checkstyle)`, `Testes unitários e cobertura`, `Integração (Postgres + Kafka)`, `Segurança (Trivy)`.
- Repositório: `cauacouto/btc-monitor`; API `https://api.github.com`, sem token, com header `User-Agent: btc-monitor-deploy`.
- Avisos só com `OPS_TELEGRAM_BOT_TOKEN` / `OPS_TELEGRAM_CHAT_ID`. O script **nunca** lê `TELEGRAM_BOT_TOKEN` nem `TELEGRAM_CHAT_ID`.
- Nenhum teste fala com GitHub, Telegram ou Docker reais (servidor HTTP falso / `executar` falso).
- Estado em `~/.local/state/btc-monitor/deploy.json`, saída do último deploy em `~/.local/state/btc-monitor/deploy-saida.log`. Nenhum segredo no estado.
- Intervalos: timer 2 min; aviso de CI incompleto após 60 min (uma vez); SHA com CI vermelho reconsultado no máximo a cada 10 min, sem novo aviso; saúde em até 180 s, consultando a cada 10 s; no máximo 2 tentativas de deploy por SHA.
- Mensagens de Telegram cortadas em 4000 caracteres; falha leva as últimas 20 linhas da saída do deploy.
- Commits: `git -c user.name=cauacouto -c user.email=157544728+cauacouto@users.noreply.github.com commit ...`, mensagem em pt-BR, terminando com `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Testes: `python -m unittest discover -s scripts -p "test_*.py" -v` (o job de Lint do CI já roda isso).

**Decisão sobre o desenho (refinamento):** "o que está no ar" é `estado["no_ar"]`, não o `HEAD` do git. O `deploy.sh` move o `HEAD` *antes* do `compose up`. Se a VM cair no meio, o `HEAD` já aponta para o commit novo, mas os contêineres não, e comparar com o `HEAD` deixaria o commit para trás para sempre. Com estado vazio (primeira rodada depois de instalar), o commit atual da `main` é subido. É idempotente e serve de confirmação da instalação.

## Review Focus

1. **CI re-rodado depois de vermelho** (flaky): o SHA marcado `ci_vermelho` precisa subir quando os checks ficarem verdes. Por isso a reconsulta a cada 10 min, e para cada nome vale o check-run mais recente (maior `id`). Teste na Task 2 (`avaliar_ci`) e na Task 4.
2. **Commit só de docs** (a imagem não muda e o `app` não é recriado): a saúde tem que passar pelo log desde o início do deploy, sem exigir contêiner novo. Teste na Task 3.
3. **GitHub fora do ar / 403 de limite / rede caída**: nenhuma mudança de estado, nenhuma mensagem, nova tentativa na próxima rodada. Teste na Task 4.
4. **Repo da VM divergente** (`merge --ff-only` falha): marca `falhou`, avisa uma vez, não tenta a cada 2 min. Teste na Task 4 (resultado do `deploy.sh` ≠ 0).
5. **Deploy interrompido** (VM reiniciou com o SHA em `deployando`): a próxima rodada tenta de novo, no máximo 2 vezes, e depois marca `falhou` e avisa. Teste na Task 4.

---

### Task 1: `deploy.sh` com SHA opcional e trava

**Files:**
- Modify: `scripts/deploy.sh`
- Test: `scripts/test_deploy_sh.py` (novo)

**Interfaces:**
- Produces: `./scripts/deploy.sh [sha]`. Sem argumento: `git pull --ff-only` (como hoje). Com SHA (7–40 caracteres `[0-9a-f]`): `git fetch -q origin main` + `git merge --ff-only <sha>`. SHA inválido: sai com código 2, sem mexer no repo. Trava exclusiva com `flock` em `.git/deploy.lock`, pegando antes de tudo, inclusive da checagem de segredos. Sem `flock` instalado, segue sem trava e escreve um aviso.

- [ ] **Step 1: Escrever os testes** em `scripts/test_deploy_sh.py`, com `@unittest.skipIf(os.name == "nt" or not shutil.which("flock"), "precisa de sh + flock (roda no CI Linux)")`.
  Montagem: repo `origem` (bare) num tempdir. Um clone de trabalho cria o commit A com `scripts/deploy.sh` (cópia do real) e `docker-compose.prod.yml` vazio, e dá push. Depois, `vm` = clone da origem em A. Mais dois commits B e C vão para a origem. Uma pasta `bin` falsa entra no começo do `PATH`:
  - `doppler`: descarta argumentos até `--`, exporta `DB_USER DB_PASSWORD TELEGRAM_BOT_TOKEN TELEGRAM_CHAT_ID GRAFANA_ADMIN_PASSWORD` com `x` e faz `exec "$@"`;
  - `docker`: anexa `"$@"` em `$FAKE_DOCKER_LOG` e sai 0.

  Identidade do git por `GIT_AUTHOR_*`/`GIT_COMMITTER_*` no env.
  - `test_com_sha_sobe_exatamente_aquele_commit`: `vm/scripts/deploy.sh <B>`, depois `git -C vm rev-parse HEAD == B`. O log do docker tem `compose -f docker-compose.prod.yml up -d --build`.
  - `test_sem_argumento_sobe_o_topo_da_main`: sem argumento, `HEAD == C`.
  - `test_sha_invalido_nao_mexe_no_repo`: argumento `"main;true"` dá código 2 e `HEAD == A`. O log do docker continua vazio.
  - `test_trava_espera_outro_deploy`: segura `flock vm/.git/deploy.lock sleep 3` em background (`subprocess.Popen`) e, 0,5 s depois, roda `deploy.sh <B>`. Leva ≥ 2 s e termina com 0.

- [ ] **Step 2: Rodar e ver falhar**
  Run: `python -m unittest scripts/test_deploy_sh.py -v` num Linux (ou WSL). No Windows os testes são pulados, então a verificação real é no CI.
  Expected: `test_com_sha...` e `test_sha_invalido...` FAIL (hoje o argumento é ignorado e o pull vai até C).

- [ ] **Step 3: Implementar em `scripts/deploy.sh`.** Depois do `cd`: `exec 9>.git/deploy.lock` + `flock 9` (quando existir). Validação do `$1` com `case` (`''|*[!0-9a-f]*`) mais comprimento 7–40, rodando só se houver argumento. Trocar `git pull --ff-only` pelo ramo com/sem SHA. Atualizar o comentário do topo com o uso novo.

- [ ] **Step 4: Rodar e ver passar**
  Run: `sh -n scripts/deploy.sh && python -m unittest discover -s scripts -p "test_*.py" -v`
  Expected: sintaxe ok. No Linux, os 4 testes novos PASS e os do vigia continuam PASS.

- [ ] **Step 5: Commit** — `feat: deploy.sh aceita SHA e trava deploys simultâneos`

---

### Task 2: Núcleo puro do `deploy_automatico.py`

**Files:**
- Create: `scripts/deploy_automatico.py`
- Test: `scripts/test_deploy_automatico.py`

**Interfaces:**
- Produces:
  - `CHECKS_EXIGIDOS: tuple[str, ...]` (os 4 nomes acima), `REPO = "cauacouto/btc-monitor"`, `LIMITE_MENSAGEM = 4000`, `LIMITE_COMMITS = 50`.
  - `avaliar_ci(check_runs: list[dict]) -> tuple[str, list[str]]`. Devolve `("verde", [])`, `("pendente", nomes_faltando_ou_rodando)` ou `("vermelho", nomes_com_conclusao_ruim)`. Para cada nome exigido vale o run de maior `id`. Ausente ou `status != "completed"` conta como pendente. `conclusion != "success"` conta como vermelho. Vermelho tem prioridade sobre pendente. Checks com outros nomes são ignorados.
  - `carregar_estado(caminho: Path) -> dict` (ausente ou corrompido → `{"no_ar": None, "commits": {}}`) e `salvar_estado(caminho: Path, estado: dict) -> None`. Cria a pasta, grava de forma atômica (arquivo temporário + `os.replace`) e mantém no máximo `LIMITE_COMMITS` entradas em `commits` (descarta as mais antigas pela ordem de inserção). `no_ar` nunca é descartado.
  - Mensagens (`sha` curto = 7 primeiros caracteres, sempre com o título do commit, cortadas em 4000):
    - `mensagem_sucesso(sha: str, titulo: str, duracao_s: float) -> str`, primeira linha `✅ deploy {curto} no ar`;
    - `mensagem_falha(sha: str, titulo: str, etapa: str, saida: str) -> str`, primeira linha `❌ deploy {curto} falhou ({etapa})`, com a saída num bloco no final;
    - `mensagem_ci_vermelho(sha: str, titulo: str, checks: list[str]) -> str`, primeira linha `⛔ {curto} não sobe: CI vermelho`;
    - `mensagem_ci_incompleto(sha: str, titulo: str, minutos: int) -> str`, primeira linha `⏳ {curto} sem CI completo há {minutos} min`.
    - A etapa é `"deploy.sh"`, `"saúde"` ou `"interrompido"`.

- [ ] **Step 1: Escrever os testes** (`class NucleoTest`):
  - `test_ci_verde_com_os_4_checks_success`;
  - `test_ci_pendente_quando_falta_um_check`: o nome faltante aparece na lista;
  - `test_ci_pendente_quando_um_esta_rodando` (`status="in_progress"`);
  - `test_ci_vermelho_com_failure_cancelled_ou_skipped`;
  - `test_ci_vermelho_prevalece_sobre_pendente`;
  - `test_ci_vale_o_run_mais_recente_por_nome`: run id 1 `failure` e id 2 `success` dão `verde` (Review Focus 1);
  - `test_ci_ignora_checks_de_outros_nomes`;
  - `test_ci_nome_trocado_nunca_passa`: `Lint` no lugar de `Lint (Checkstyle)` dá `pendente`;
  - `test_estado_ida_e_volta`, `test_estado_corrompido_vira_vazio`, `test_estado_limita_50_commits_e_preserva_no_ar`;
  - `test_mensagens_primeira_linha_e_sha_curto`, `test_mensagem_falha_corta_em_4000`, `test_mensagens_preservam_acentos`.

- [ ] **Step 2: Rodar e ver falhar** — `python -m unittest scripts/test_deploy_automatico.py -v`. Expected: `ModuleNotFoundError: deploy_automatico`.

- [ ] **Step 3: Implementar** as funções acima. Docstring do módulo no estilo do `vigia_alertas.py`: o que faz, como roda (timer systemd, `doppler run`) e o link do desenho.

- [ ] **Step 4: Rodar e ver passar** — mesmo comando. Expected: todos PASS.

- [ ] **Step 5: Commit** — `feat: núcleo do deploy automático (regras do CI, estado, mensagens)`

---

### Task 3: Integrações (GitHub, git, deploy, saúde, Telegram de ops)

**Files:**
- Modify: `scripts/deploy_automatico.py`
- Test: `scripts/test_deploy_automatico.py` (`class IntegracoesTest`; reaproveitar o padrão `ServidorFalso` do `test_vigia_alertas.py`, copiando a classe)

**Interfaces:**
- Consumes: `enviar_telegram(token, chat_id, texto, api_base=..., timeout=...) -> bool`, importada de `vigia_alertas` (mesma pasta; não loga o token).
- Produces (`executar` tem a assinatura de `subprocess.run`):
  - `class GithubIndisponivel(Exception)`.
  - `buscar_check_runs(sha: str, api_base: str = "https://api.github.com", timeout: float = 10) -> list[dict]`. Faz `GET {api_base}/repos/{REPO}/commits/{sha}/check-runs?per_page=100` com `Accept: application/vnd.github+json` e `User-Agent: btc-monitor-deploy`, e devolve `["check_runs"]`. HTTP ≠ 200, rede caída, JSON inválido ou falta da chave levantam `GithubIndisponivel`.
  - `sha_remoto(repo: Path, executar) -> str`: `git fetch -q origin main` e depois `git rev-parse origin/main` (`check=True`, timeout 60 s).
  - `titulo_commit(repo: Path, sha: str, executar) -> str`: `git log -1 --format=%s <sha>`.
  - `rodar_deploy(repo: Path, sha: str, saida: Path, executar, timeout_s: int = 2400) -> bool`. Roda `./scripts/deploy.sh <sha>` com `cwd=repo` e stdout+stderr no arquivo `saida` (sobrescrito). `TimeoutExpired` dá `False`.
  - `ultimas_linhas(caminho: Path, n: int = 20) -> str`, com arquivo ausente devolvendo `""`.
  - `app_saudavel(repo: Path, inicio: datetime, executar, dormir, espera_s: int = 180, intervalo_s: int = 10) -> tuple[bool, str]`. Repete até o prazo `docker compose -f docker-compose.prod.yml ps -q app`, `docker inspect -f "{{.State.Status}} {{.RestartCount}}" <id>` e `docker compose -f docker-compose.prod.yml logs --since <inicio em ISO UTC> app`.
    - Grava o `RestartCount` da 1ª observação.
    - Se o contador subir, devolve `(False, "app reiniciou")`.
    - Com `running` e `"preço coletado"` no log, devolve `(True, "")`.
    - No fim do prazo, devolve `(False, "sem 'preço coletado' em 180 s (status: <último>)")`.
    - O prazo é contado pelas iterações (`espera_s // intervalo_s`) para ser testável sem relógio.
  - `criar_enviar(env: Mapping[str, str], api_base: str = "https://api.telegram.org") -> Callable[[str], bool]`. Lê **só** `OPS_TELEGRAM_BOT_TOKEN` e `OPS_TELEGRAM_CHAT_ID`. Se faltar algum, devolve uma função que loga `sem OPS_TELEGRAM_*: aviso não enviado` e retorna `False`.

- [ ] **Step 1: Escrever os testes:**
  - `test_buscar_check_runs_ok_manda_user_agent`: o servidor falso confere o header e o caminho `/repos/cauacouto/btc-monitor/commits/<sha>/check-runs`;
  - `test_buscar_check_runs_403_500_json_ruim_e_rede_viram_indisponivel` (rede: porta fechada);
  - `test_rodar_deploy_grava_saida_e_devolve_codigo` e `test_rodar_deploy_timeout_devolve_false` (`executar` falso);
  - `test_saude_ok_sem_recriar_contêiner`: o `RestartCount` igual e o `StartedAt` antigo não importam; `running` + log com `preço coletado` dá `True` (Review Focus 2);
  - `test_saude_reinicio_falha`: contador 0 e depois 1 dá `(False, "app reiniciou")`;
  - `test_saude_timeout_sem_log`: `dormir` chamado `espera_s // intervalo_s` vezes; devolve `False` e a mensagem contém `180 s`;
  - `test_enviar_usa_so_o_bot_de_ops`: env com `TELEGRAM_BOT_TOKEN=prd` e `OPS_TELEGRAM_BOT_TOKEN=ops`. O servidor falso recebe `/botops/sendMessage` e nunca `/botprd/`;
  - `test_enviar_sem_ops_nao_faz_requisicao`: env só com `TELEGRAM_BOT_TOKEN`, devolve `False`, servidor sem requisições;
  - `test_ultimas_linhas`.

- [ ] **Step 2: Rodar e ver falhar** — `python -m unittest scripts/test_deploy_automatico.py -v`. Expected: `ImportError` dos nomes novos.

- [ ] **Step 3: Implementar** as funções.

- [ ] **Step 4: Rodar e ver passar** — `python -m unittest discover -s scripts -p "test_*.py" -v`. Expected: todos PASS.

- [ ] **Step 5: Commit** — `feat: integrações do deploy automático (GitHub, deploy.sh, saúde, ops)`

---

### Task 4: A rodada e o `principal`

**Files:**
- Modify: `scripts/deploy_automatico.py`
- Test: `scripts/test_deploy_automatico.py` (`class RodadaTest`)

**Interfaces:**
- Consumes: tudo das Tasks 2 e 3.
- Produces:
  - `@dataclass class Dependencias`, com os campos `executar`, `buscar_check_runs: Callable[[str], list[dict]]`, `enviar: Callable[[str], bool]`, `dormir: Callable[[float], None]` e `agora: Callable[[], datetime]` (UTC).
  - `rodada(repo: Path, caminho_estado: Path, saida_deploy: Path, deps: Dependencias) -> str`. Devolve `"nada_novo" | "git_indisponivel" | "ignorado" | "github_indisponivel" | "aguardando_ci" | "ci_vermelho" | "no_ar" | "falhou"`.
  - `principal(argv: list[str] | None = None) -> int`. Aceita `--repo` (padrão: pasta-pai de `scripts/`) e `--estado` (padrão `~/.local/state/btc-monitor/deploy.json`); a saída do deploy fica ao lado do estado (`deploy-saida.log`). Loga em stderr (vai para o journald), monta as `Dependencias` reais com `criar_enviar(os.environ)` e devolve 0. Uma exceção inesperada é logada sem o env e devolve 1. Tem `if __name__ == "__main__": sys.exit(principal())`.

Algoritmo da `rodada` (o registro do SHA fica em `estado["commits"][sha]`, com os campos `visto_em`, `verificado_em`, `resultado`, `tentativas` e `avisou_incompleto`):

```
alvo = sha_remoto(...)                       # erro do git → "git_indisponivel" (só log)
se alvo == estado["no_ar"] → "nada_novo"
reg = commits.setdefault(alvo, {visto_em: agora, tentativas: 0})
resultado "falhou" → "ignorado"
resultado "ci_vermelho" e agora − verificado_em < 10 min → "ignorado"
runs = buscar_check_runs(alvo)               # GithubIndisponivel → "github_indisponivel" (sem salvar, sem aviso)
reg.verificado_em = agora
pendente → se agora − visto_em ≥ 60 min e não avisou_incompleto: avisa, marca → "aguardando_ci"
vermelho → se resultado ≠ "ci_vermelho": avisa; resultado = "ci_vermelho" → "ci_vermelho"
verde:
  se tentativas ≥ 2 → resultado "falhou", avisa (etapa "interrompido") → "falhou"
  tentativas += 1; resultado = "deployando"; SALVA o estado antes de rodar
  rodar_deploy falso → "falhou", avisa (etapa "deploy.sh", últimas linhas) → "falhou"
  app_saudavel falso → "falhou", avisa (etapa "saúde", motivo + últimas linhas) → "falhou"
  ok → resultado "no_ar"; estado.no_ar = alvo; avisa sucesso com duração → "no_ar"
salva o estado (em todo caminho que mudou algo)
```

Falha do Telegram ao avisar não muda o resultado (só log).

- [ ] **Step 1: Escrever os testes** com `Dependencias` falsas (o `executar` falso responde por comando; `agora` controlável; `enviar` acumula as mensagens numa lista):
  - `test_nada_novo_nao_chama_api`;
  - `test_primeira_rodada_com_estado_vazio_sobe_a_main`;
  - `test_ci_pendente_aguarda_sem_aviso_e_avisa_uma_vez_apos_60_min`;
  - `test_ci_vermelho_avisa_uma_vez_e_nao_sobe`;
  - `test_ci_vermelho_que_fica_verde_sobe_depois_de_10_min` (Review Focus 1);
  - `test_github_indisponivel_nao_muda_estado_nem_avisa` (Review Focus 3);
  - `test_deploy_sh_falhou_marca_e_nao_repete` (Review Focus 4): duas rodadas, uma só chamada a `deploy.sh` e uma só mensagem;
  - `test_saude_falhou_avisa_com_motivo_e_nao_atualiza_no_ar`;
  - `test_deployando_interrompido_tenta_de_novo_e_desiste_na_terceira` (Review Focus 5);
  - `test_sucesso_atualiza_no_ar_e_avisa`: a mensagem começa com `✅ deploy` e traz o título do commit;
  - `test_aviso_que_falha_nao_muda_resultado`;
  - `test_principal_com_estado_em_tempdir_devolve_0` (tudo falso via `mock.patch` das funções de integração).

- [ ] **Step 2: Rodar e ver falhar** — `python -m unittest scripts/test_deploy_automatico.py -v`. Expected: `ImportError: rodada`.

- [ ] **Step 3: Implementar** `Dependencias`, `rodada` e `principal`.

- [ ] **Step 4: Rodar e ver passar** — `python -m unittest discover -s scripts -p "test_*.py" -v`. Expected: todos PASS.

- [ ] **Step 5: Commit** — `feat: rodada do deploy automático`

---

### Task 5: systemd, instalador e documentação

**Files:**
- Create: `deploy/systemd/btc-monitor-deploy.service`, `deploy/systemd/btc-monitor-deploy.timer`, `scripts/instalar-deploy-automatico.sh`
- Modify: `docs/deploy-oracle.md`, `README.md`

**Interfaces:**
- Consumes: `python3 scripts/deploy_automatico.py --repo <pasta>` (Task 4), `deploy.sh <sha>` (Task 1).
- Produces: as units, com os marcadores `__USUARIO__` e `__REPO__`, que o instalador substitui.
  - `.service`:
    - `Type=oneshot`, `User=__USUARIO__`, `WorkingDirectory=__REPO__`;
    - `ExecStart=/usr/bin/doppler run -- /usr/bin/python3 __REPO__/scripts/deploy_automatico.py --repo __REPO__`;
    - `TimeoutStartSec=45min`;
    - `After=` e `Wants=network-online.target`, além de `After=docker.service`.
  - `.timer`: `OnBootSec=2min`, `OnUnitActiveSec=2min`, `WantedBy=timers.target`.
  - `instalar-deploy-automatico.sh`, executado na VM, na pasta do repo, com o usuário normal:
    - confere `doppler secrets --only-names` e avisa se faltar `OPS_TELEGRAM_BOT_TOKEN` ou `OPS_TELEGRAM_CHAT_ID` (não bloqueia);
    - renderiza as units com `sed` (usuário = `$(id -un)`, repo = `$(pwd -P)`);
    - roda `sudo install -m 644` em `/etc/systemd/system/`, depois `sudo systemctl daemon-reload` e `sudo systemctl enable --now btc-monitor-deploy.timer`;
    - imprime `systemctl list-timers btc-monitor-deploy.timer` e como ver os logs (`journalctl -u btc-monitor-deploy -f`).

- [ ] **Step 1: Escrever as units e o instalador.**

- [ ] **Step 2: Verificar** — `sh -n scripts/instalar-deploy-automatico.sh scripts/deploy.sh`. Expected: sem saída. (O `systemd-analyze verify` só existe na VM e fica no passo de conferência da doc.)

- [ ] **Step 3: Documentação.** Em `docs/deploy-oracle.md`:
  - linha 75: `TELEGRAM_CHAT_ID` passa a ser "id do canal público (CryptoPulse), ou o seu chat com o bot";
  - nova seção **"9. Deploy automático"**:
    - como funciona, em 5 linhas;
    - instalar (`./scripts/instalar-deploy-automatico.sh`) e conferir (`systemctl list-timers`, `journalctl -u btc-monitor-deploy`, o ✅ no bot de ops na primeira rodada);
    - onde ficam o estado e a saída;
    - pausar (`sudo systemctl stop btc-monitor-deploy.timer`) e religar;
    - rollback manual (`git checkout <sha anterior>`, `doppler run -- docker compose -f docker-compose.prod.yml up -d --build`; ao voltar para a `main`, `git checkout main`; o timer pausado enquanto isso);
    - "commit que falhou não é repetido: faça um novo merge ou rode `./scripts/deploy.sh`";
  - em **Riscos conhecidos**, a linha "Porta 22 aberta para o mundo": opcional restringir a Security List ao seu IP `/32`; se o IP mudar, use o *Cloud Shell* ou a *Console Connection* da Oracle;
  - na tabela da seção 8 (Operação), "Atualizar" passa a ser "automático após merge com CI verde; manual: `./scripts/deploy.sh`".
  
  No `README.md`: o selo do Spring Boot vai para `4.2.0` (linha 20), e a seção **Deploy** ganha um item "deploy automático: a VM sobe sozinha cada merge na `main` com CI verde (timer systemd, sem acesso do GitHub à VM)". Os `scripts/` na árvore citam `deploy_automatico.py`.

- [ ] **Step 4: Rodar a suíte inteira** — `python -m unittest discover -s scripts -p "test_*.py" -v` e `./mvnw -B -ntp -q checkstyle:check`. Expected: tudo PASS (o checkstyle só confirma que nada de Java mudou).

- [ ] **Step 5: Commit** — `feat: timer systemd e documentação do deploy automático`
