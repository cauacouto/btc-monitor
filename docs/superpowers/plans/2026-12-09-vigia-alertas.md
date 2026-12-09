# Vigia de alertas — plano de implementação

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Script no PC que, a cada 5 min, pega alertas novos do Grafana, roda `claude -p` num worktree para investigar e abrir PR, e manda o diagnóstico no bot de dev.

**Architecture:** Um módulo Python só com biblioteca padrão (`scripts/vigia_alertas.py`): partes puras (seleção, estado, mensagem, leitura do resultado) testadas direto; partes com efeito (HTTP, git, `claude`) finas e testadas com servidor HTTP falso ou `unittest.mock`. O prompt do agente fica num arquivo à parte. Um `.ps1` registra a tarefa no Agendador do Windows, rodando sob `doppler run`.

**Tech Stack:** Python 3.12 (stdlib: `urllib`, `json`, `subprocess`, `logging`, `unittest`), Claude Code CLI, `git worktree`, `gh`, PowerShell 5.1 + `ScheduledTasks`, Doppler CLI.

**Spec:** `docs/superpowers/specs/2026-12-09-vigia-alertas-design.md`

## Global Constraints

- Só biblioteca padrão do Python; nenhuma dependência nova no repo.
- Código, nomes, logs e mensagens em pt-BR.
- Segredos só do ambiente (Doppler); nunca gravados em arquivo, log ou estado.
- Nenhum teste fala com o Telegram real nem com o Grafana real: servidor HTTP falso local (`http.server` em `127.0.0.1:0`).
- Estado, logs e worktrees em `%LOCALAPPDATA%\btc-monitor\vigia\` (sobrescrevível por `VIGIA_DIR`), nunca no repo.
- Horários na mensagem em Brasília com offset fixo UTC−3 (`timezone(timedelta(hours=-3))`): `zoneinfo` não tem base no Windows sem o pacote `tzdata`, e o Brasil não tem horário de verão.
- Mensagem do Telegram em texto puro (sem `parse_mode`), cortada em 4000 caracteres.
- Commits com `git -c user.name=cauacouto -c user.email=157544728+cauacouto@users.noreply.github.com commit ...`, mensagem em pt-BR terminando com `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Testes rodam com: `python -m unittest discover -s scripts -p "test_*.py" -v`

## Review Focus

1. **Resumo com acento** ("últimos") chega certo no Telegram: a resposta do Grafana é decodificada como UTF-8, nunca pela página de código do Windows → testes `test_buscar_alertas_decodifica_utf8` (Task 2) e `test_mensagem_preserva_acentos` (Task 1).
2. **Túnel fechado / Grafana parado** → sai com código 0, sem Telegram, sem mexer no estado → `test_principal_grafana_fora_nao_envia_nem_marca` (Task 3).
3. **Agente trava ou devolve lixo** → mensagem "falha" com o caminho do log e disparo marcado, para não repetir a cada 5 min → `test_ler_resultado_saida_quebrada` (Task 1), `test_rodar_agente_timeout_devolve_vazio` (Task 2), `test_principal_agente_falha_envia_e_marca` (Task 3).
4. **Mesmo disparo em várias execuções** é tratado uma vez; **regra que resolve e volta** é tratada de novo → `test_escolher_novo_ignora_tratado`, `test_escolher_novo_regra_que_voltou` (Task 1).
5. **Token nunca vaza**: falha no Telegram não loga a URL com token; o agente não herda tokens/chaves → `test_enviar_telegram_falha_nao_loga_token`, `test_ambiente_do_agente_remove_segredos` (Task 2).
6. **PC desligou no meio** (trava órfã) não bloqueia o vigia para sempre → `test_trava_velha_e_reassumida` (Task 2).

---

### Task 1: Núcleo puro (disparos, estado, resultado, mensagem) + testes no CI

**Files:**
- Create: `scripts/vigia_alertas.py`
- Create: `scripts/test_vigia_alertas.py`
- Modify: `.github/workflows/ci.yml` (job `Lint (Checkstyle)`: novo passo depois do Checkstyle)

**Interfaces:**
- Produces:
  - `@dataclass(frozen=True) class Disparo: chave: str; regra_uid: str; titulo: str; resumo: str; inicio: datetime; bruto: dict`
  - `disparos_ativos(alertas: list[dict]) -> list[Disparo]` — só `status.state == "active"`; `chave = f"{fingerprint}@{startsAt}"`; `regra_uid = labels["__alert_rule_uid__"]`; `titulo = labels["alertname"]`; `resumo = annotations.get("summary", "")`; `inicio` com fuso (UTC).
  - `escolher_novo(disparos: list[Disparo], tratados: set[str]) -> Disparo | None` — o mais antigo (`inicio`) ainda não tratado.
  - `carregar_estado(caminho: Path) -> set[str]` / `salvar_estado(caminho: Path, tratados: set[str]) -> None` — JSON `{"tratados": [...]}`; arquivo ausente → vazio; JSON inválido → renomeia para `estado.json.corrompido` e devolve vazio; ao salvar, mantém só as 200 chaves mais recentes (ordem de inserção via lista) e grava atômico (`.tmp` + `os.replace`).
  - `nome_branch(d: Disparo, agora: datetime) -> str` → `fix/alerta-<regra_uid>-<AAAAMMDD-HHMM>` (horário de Brasília).
  - `@dataclass(frozen=True) class Resultado: acao: str; causa: str; pr: str | None; proximo_passo: str` — `acao ∈ {"pr", "pr_existente", "sem_pr", "falha"}`.
  - `ler_resultado(saida: str, caminho_log: str) -> Resultado` — `saida` é o stdout de `claude -p --output-format json` (objeto com `result` e `is_error`). Pega o **último** objeto JSON dentro de `result` que tenha a chave `"acao"` (regex `\{[^{}]*"acao"[^{}]*\}`, tolera cerca ```` ```json ````). Qualquer falha (stdout vazio, não-JSON, `is_error: true`, sem objeto, `acao` fora do conjunto) → `Resultado("falha", "O agente não devolveu um diagnóstico legível.", None, f"Veja o log: {caminho_log}")`.
  - `montar_mensagem(d: Disparo, ambiente: str, r: Resultado) -> str`.

- [ ] **Step 1: Escrever os testes que falham** em `scripts/test_vigia_alertas.py` (fixture: o JSON real abaixo, que é o que o Grafana 13.3.2 devolve)

```python
ALERTA = {"fingerprint": "bd928579bb9038a7", "startsAt": "2026-12-09T02:56:20.000Z",
          "status": {"state": "active", "silencedBy": [], "inhibitedBy": []},
          "labels": {"__alert_rule_uid__": "coleta-parada", "alertname": "Coleta parada"},
          "annotations": {"summary": "Nenhuma coleta com sucesso na Binance nos últimos 5 minutos."}}

def test_disparos_ativos_monta_chave_e_campos(self):
    [d] = disparos_ativos([ALERTA, {**ALERTA, "status": {"state": "suppressed"}}])
    self.assertEqual(d.chave, "bd928579bb9038a7@2026-12-09T02:56:20.000Z")
    self.assertEqual((d.regra_uid, d.titulo), ("coleta-parada", "Coleta parada"))
    self.assertEqual(d.inicio, datetime(2026, 12, 9, 2, 56, 20, tzinfo=timezone.utc))

def test_escolher_novo_ignora_tratado(self):        # 2 disparos; o mais antigo já tratado → devolve o outro; ambos → None
def test_escolher_novo_regra_que_voltou(self):      # mesmo fingerprint, startsAt novo → é escolhido
def test_estado_ida_e_volta_e_limite_200(self):     # salva 250 chaves → carrega as 200 últimas
def test_estado_corrompido_vira_vazio(self):        # "{" no arquivo → set() e existe estado.json.corrompido
def test_nome_branch_em_brasilia(self):
    self.assertEqual(nome_branch(d, datetime(2026, 12, 9, 2, 56, tzinfo=timezone.utc)),
                     "fix/alerta-coleta-parada-20261208-2356")
def test_ler_resultado_pr(self):                    # result = 'texto...\n```json\n{"acao":"pr","causa":"x","pr":"https://github.com/a/b/pull/9","proximo_passo":"revisar"}\n```'
def test_ler_resultado_pega_o_ultimo_objeto(self):  # dois objetos com "acao" → vale o segundo
def test_ler_resultado_saida_quebrada(self):        # para "", "não é json", '{"is_error": true, "result": "..."}', acao="outra" → acao == "falha" e "Veja o log: C:/x.log" no proximo_passo
def test_mensagem_preserva_acentos(self):           # "últimos" e "Coleta parada (dev)" presentes; "08/12 23:56" (Brasília)
def test_mensagem_corta_em_4000(self):              # causa com 10_000 chars → len(msg) <= 4000
```

Formato da mensagem (cópia fixa):

```
🔎 {titulo} ({ambiente}) — desde {dd/mm HH:MM} (Brasília)
{resumo}

Causa: {causa}
{linha_final}
```
`linha_final`: `pr` → `PR aberto: {pr}`; `pr_existente` → `Já existe PR: {pr}`; `sem_pr` → `Sem PR. Próximo passo: {proximo_passo}`; `falha` → `⚠️ Investigação falhou. {proximo_passo}`.

- [ ] **Step 2: Rodar e ver falhar** — `python -m unittest discover -s scripts -p "test_*.py" -v` → `ModuleNotFoundError: No module named 'vigia_alertas'`.
- [ ] **Step 3: Implementar as funções acima** em `scripts/vigia_alertas.py`.
- [ ] **Step 4: Rodar e ver passar** — mesmo comando → `OK`.
- [ ] **Step 5: Passo no CI** — em `.github/workflows/ci.yml`, job `Lint (Checkstyle)`, depois do passo `Checkstyle`:

```yaml
      - name: Testes do vigia de alertas
        run: python3 -m unittest discover -s scripts -p "test_*.py" -v
```
- [ ] **Step 6: Commit** — `feat: núcleo do vigia de alertas (seleção, estado, diagnóstico, mensagem)`.

---

### Task 2: Integrações (Grafana, Telegram, trava, git, agente)

**Files:**
- Modify: `scripts/vigia_alertas.py`
- Modify: `scripts/test_vigia_alertas.py`

**Interfaces:**
- Consumes: nada da Task 1 além do módulo.
- Produces:
  - `class GrafanaIndisponivel(Exception)`
  - `buscar_alertas(url: str, usuario: str, senha: str, timeout: float = 10) -> list[dict]` — `GET {url}/api/alertmanager/grafana/api/v2/alerts?active=true&silenced=false&inhibited=false` com Basic auth; `json.loads(resp.read())` (bytes → UTF-8). Erro de conexão, timeout, HTTP ≥ 400 ou corpo não-JSON → `GrafanaIndisponivel` (mensagem com o código HTTP, sem senha).
  - `enviar_telegram(token: str, chat_id: str, texto: str, api_base: str = "https://api.telegram.org", timeout: float = 10) -> bool` — `POST {api_base}/bot{token}/sendMessage`, form `chat_id`, `text`. Nunca levanta; em erro loga `"Telegram recusou: HTTP {code}"` ou `"Telegram inacessível: {tipo do erro}"` — **nunca** a URL nem `str(exc)` de `URLError` (pode conter a URL).
  - `adquirir_trava(caminho: Path, agora: float, validade_s: int = 2400) -> bool` (cria com `os.O_CREAT | os.O_EXCL`, conteúdo = `agora`; se existe e é mais velha que `validade_s`, substitui e devolve `True`) / `liberar_trava(caminho: Path) -> None`.
  - `preparar_worktree(repo: Path, destino: Path, branch: str) -> None` — `git -C repo fetch origin main` e `git -C repo worktree add -b {branch} {destino} origin/main`; erro → `subprocess.CalledProcessError` sobe.
  - `remover_worktree(repo: Path, destino: Path, branch: str, apagar_branch: bool) -> None` — `git worktree remove --force`, depois `git branch -D` se `apagar_branch`; erros só logados.
  - `ambiente_do_agente(env: Mapping[str, str]) -> dict[str, str]` — cópia sem as variáveis cujo nome contém `TOKEN`, `KEY`, `PASSWORD`, `SECRET` ou `DB_` (exceto `GRAFANA_SENHA`, que é mantida).
  - `comando_agente(claude: str) -> list[str]`:
    ```
    [claude, "-p", "--output-format", "json", "--max-turns", "60",
     "--allowedTools", "Read,Edit,Write,Grep,Glob,Bash(curl:*),Bash(docker ps:*),Bash(docker logs:*),Bash(./mvnw:*),Bash(git:*),Bash(gh pr list:*),Bash(gh pr view:*),Bash(gh pr create:*)",
     "--disallowedTools", "Bash(git push --force:*),Bash(git push -f:*),Bash(git push origin main:*),Bash(gh pr merge:*),Bash(ssh:*)"]
    ```
  - `rodar_agente(cmd: list[str], prompt: str, cwd: Path, env: dict, caminho_log: Path, timeout_s: int = 1800) -> str` — `subprocess.run(cmd, input=prompt, cwd=cwd, env=env, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout_s)`; grava stdout e stderr no log; devolve stdout. `TimeoutExpired` ou `FileNotFoundError` → registra no log e devolve `""`. (Prompt vai por stdin: evita limite de tamanho e aspas da linha de comando do Windows.)

- [ ] **Step 1: Testes que falham** (servidor falso: `ThreadingHTTPServer(("127.0.0.1", 0), Handler)` numa thread; o handler responde o status e corpo configurados e guarda a última requisição)
  - `test_buscar_alertas_decodifica_utf8` — corpo `json.dumps([ALERTA], ensure_ascii=False).encode("utf-8")` → `"últimos"` no `summary`; requisição chegou com `Authorization: Basic ...` e a query `active=true&silenced=false&inhibited=false`.
  - `test_buscar_alertas_erros_viram_indisponivel` — 401, 502, corpo `"<html>"`, e porta fechada (servidor já desligado) → `GrafanaIndisponivel`.
  - `test_enviar_telegram_ok` — 200 → `True`; corpo do POST tem `chat_id=-100` e o texto com acento.
  - `test_enviar_telegram_falha_nao_loga_token` — 400 e porta fechada → `False`; com `assertLogs`, nenhuma linha contém `"TOKEN-FALSO"`.
  - `test_trava_exclusiva` — 1ª `True`, 2ª `False`; depois de `liberar_trava`, `True`.
  - `test_trava_velha_e_reassumida` — trava com `agora=0`, nova tentativa com `agora=2401` → `True`.
  - `test_ambiente_do_agente_remove_segredos` — entra `OPS_TELEGRAM_BOT_TOKEN, TELEGRAM_BOT_TOKEN, GROQ_API_KEY, DB_PASSWORD, GRAFANA_ADMIN_PASSWORD, GRAFANA_SENHA, PATH` → sai só `GRAFANA_SENHA, PATH`.
  - `test_comando_agente_proibe_merge_e_push_na_main` — `"Bash(gh pr merge:*)"` e `"Bash(git push origin main:*)"` no valor de `--disallowedTools`.
  - `test_rodar_agente_timeout_devolve_vazio` — `cmd = [sys.executable, "-c", "import time; time.sleep(5)"]`, `timeout_s=1` → `""` e o log menciona `"tempo esgotado"`.
  - `test_worktree_ida_e_volta` — repo temporário (`git init`, commit, `git clone` dele para ter `origin/main`); `preparar_worktree` cria o diretório na branch pedida; `remover_worktree(..., apagar_branch=True)` some com diretório e branch.
- [ ] **Step 2: Rodar e ver falhar** → `ImportError` dos nomes novos.
- [ ] **Step 3: Implementar** as funções acima.
- [ ] **Step 4: Rodar e ver passar** → `OK`.
- [ ] **Step 5: Commit** — `feat: integrações do vigia (Grafana, Telegram, trava, worktree, agente)`.

---

### Task 3: Orquestração e prompt do agente

**Files:**
- Create: `scripts/vigia-alertas.prompt.md`
- Modify: `scripts/vigia_alertas.py` (`montar_prompt`, `principal`, `if __name__ == "__main__"`)
- Modify: `scripts/test_vigia_alertas.py`

**Interfaces:**
- Consumes: tudo das Tasks 1 e 2.
- Produces:
  - `montar_prompt(modelo: str, d: Disparo, ambiente: str, grafana_url: str, branch: str) -> str` — troca `{{ALERTA_JSON}}` (`json.dumps(d.bruto, ensure_ascii=False, indent=2)`), `{{AMBIENTE}}`, `{{GRAFANA_URL}}`, `{{BRANCH}}`, `{{REGRA_UID}}` com `str.replace` (o JSON tem chaves, nada de `format`).
  - `principal(argv: list[str] | None = None, env: Mapping[str, str] = os.environ, agora: Callable[[], datetime] = lambda: datetime.now(timezone.utc)) -> int` — CLI `--ambiente {dev,prd}` (padrão `dev`).

Fluxo de `principal` (nesta ordem):
1. Configura `logging` com `RotatingFileHandler(vigia_dir / "vigia.log", maxBytes=1_000_000, backupCount=3, encoding="utf-8")`. `vigia_dir = env["VIGIA_DIR"]` ou `%LOCALAPPDATA%\btc-monitor\vigia`.
2. Sem `OPS_TELEGRAM_BOT_TOKEN` ou `OPS_TELEGRAM_CHAT_ID` → loga erro e devolve `2`.
3. `grafana_url = env.get("GRAFANA_URL", "http://127.0.0.1:3000")`; usuário `env.get("GRAFANA_USUARIO", "admin")`; senha `GRAFANA_SENHA` → `GRAFANA_ADMIN_PASSWORD` → `"admin"` só se `ambiente == "dev"` (em `prd` sem senha → erro, `2`).
4. `buscar_alertas`; `GrafanaIndisponivel` → loga em nível info e devolve `0`.
5. `escolher_novo(disparos_ativos(...), carregar_estado(...))`; nada → `0`.
6. `adquirir_trava(vigia_dir / "vigia.lock", time.time())`; ocupada → `0`. Daqui em diante, `try/finally` com `liberar_trava`.
7. `branch = nome_branch(d, agora())`; `destino = vigia_dir / "trabalho" / branch.replace("/", "_")`; `caminho_log = vigia_dir / "logs" / f"{branch.replace('/', '_')}.log"`; `preparar_worktree(repo, destino, branch)` com `repo = Path(__file__).resolve().parent.parent`.
8. `claude = shutil.which("claude")`; ausente → `Resultado("falha", "Claude Code não encontrado no PATH.", None, "Instale/logue o Claude Code.")` sem rodar.
9. `saida = rodar_agente(comando_agente(claude), montar_prompt(...), destino, ambiente_do_agente({**env, "GRAFANA_URL":..., "GRAFANA_USUARIO":..., "GRAFANA_SENHA":..., "VIGIA_AMBIENTE": ambiente}), caminho_log)`; `r = ler_resultado(saida, str(caminho_log))`.
10. `enviar_telegram(token, chat, montar_mensagem(d, ambiente, r))`.
11. Marca `d.chave` como tratada e salva o estado (mesmo se o envio falhou — ver Review Focus 3).
12. `remover_worktree(repo, destino, branch, apagar_branch=r.acao != "pr")`. (Decisão de implementação: o worktree sai sempre; com PR, a branch já está no GitHub. Diverge do "mantém até o merge" do desenho só para não acumular pastas.)
13. Devolve `0`. Erro inesperado em 7–9 → loga com traceback, manda `Resultado("falha", "Erro no vigia: {tipo}", None, f"Veja {vigia_dir}\\vigia.log")`, marca, devolve `1`.

Conteúdo obrigatório de `scripts/vigia-alertas.prompt.md` (o texto é livre; isto não):
- Papel: investigar o alerta `{{ALERTA_JSON}}` do ambiente `{{AMBIENTE}}`; o diretório atual é um worktree na branch `{{BRANCH}}` a partir de `origin/main`.
- Como investigar, com `curl -s -u "$GRAFANA_USUARIO:$GRAFANA_SENHA"`:
  - regra e consulta: `{{GRAFANA_URL}}/api/v1/provisioning/alert-rules/{{REGRA_UID}}` e o arquivo `observabilidade/grafana/provisioning/alerting/regras.yaml`;
  - métricas: `{{GRAFANA_URL}}/api/datasources/proxy/uid/prometheus/api/v1/query?query=...` (e `query_range`);
  - logs: `{{GRAFANA_URL}}/api/datasources/proxy/uid/loki/loki/api/v1/query_range` com `query={service_name="bc-monitor"}`;
  - traces: `{{GRAFANA_URL}}/api/datasources/proxy/uid/jaeger/api/traces?service=bc-monitor`;
  - só se `{{AMBIENTE}}` = `dev`: `docker ps` e `docker logs` (contêineres `postgres`, `kafka`, `btc-monitor-*`) — em `prd` os contêineres estão na VM e **não** se acessa a VM.
- Decisão: se a causa for código ou configuração versionada do repo → corrigir com o menor diff possível, adicionar/ajustar teste, rodar `./mvnw -B -ntp -Dcheckstyle.skip verify` até passar, `./mvnw -B -ntp checkstyle:check`, um commit em pt-BR com `git -c user.name=cauacouto -c user.email=157544728+cauacouto@users.noreply.github.com commit` e a linha `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`, `git push -u origin {{BRANCH}}`, `gh pr create --base main` com título em pt-BR e corpo contendo o alerta, a causa, a evidência (consultas usadas) e terminando com `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
- Antes de corrigir: `gh pr list --state open --json headRefName,url` e procurar `headRefName` começando com `fix/alerta-{{REGRA_UID}}-` (a busca do GitHub não filtra prefixo de branch); se houver, não abrir outro (`acao: "pr_existente"`, `pr` = url dele).
- Se a causa não for código (app desligado, Binance/Telegram/IA fora, falta de segredo, máquina parada) → não commitar; `acao: "sem_pr"` com o próximo passo concreto para a pessoa.
- Proibido: push na `main`, force push, `gh pr merge`, `ssh`, mexer em `docker-compose*.yml` para "silenciar" o alerta, afrouxar a regra do alerta sem evidência de falso positivo, enviar mensagem ao Telegram, gravar segredo em arquivo.
- Português do Brasil em tudo.
- Última linha da resposta: exatamente um objeto JSON numa linha: `{"acao": "pr|pr_existente|sem_pr", "causa": "...", "pr": "url ou null", "proximo_passo": "..."}`.

- [ ] **Step 1: Testes que falham** (`unittest.mock.patch` em `buscar_alertas`, `preparar_worktree`, `remover_worktree`, `rodar_agente`, `enviar_telegram`, `shutil.which`; `VIGIA_DIR` = `tempfile.TemporaryDirectory()`; `env` com `OPS_TELEGRAM_BOT_TOKEN="TOKEN-FALSO"`, `OPS_TELEGRAM_CHAT_ID="-100"`)
  - `test_montar_prompt_troca_marcadores` — nenhum `{{` sobra; contém `"coleta-parada"` e o JSON do alerta.
  - `test_prompt_tem_regras_obrigatorias` — o arquivo real contém `"gh pr merge"`, `"main"`, `"pr_existente"`, `"sem_pr"`, `"noreply"`.
  - `test_principal_sem_telegram_devolve_2` — sem `OPS_TELEGRAM_*` → `2`, `buscar_alertas` não chamado.
  - `test_principal_grafana_fora_nao_envia_nem_marca` — `buscar_alertas` levanta `GrafanaIndisponivel` → `0`; `enviar_telegram` não chamado; `estado.json` não existe.
  - `test_principal_trata_um_disparo_e_marca` — agente devolve saída de `pr` → `enviar_telegram` chamado uma vez com `"PR aberto: https://..."`; chave no estado; `remover_worktree` com `apagar_branch=False`; segunda chamada de `principal` → `rodar_agente` não é chamado de novo.
  - `test_principal_agente_falha_envia_e_marca` — `rodar_agente` devolve `""` → mensagem com `"Investigação falhou"`; chave marcada; `apagar_branch=True`.
  - `test_principal_trava_ocupada_nao_roda` — arquivo `vigia.lock` recente → `0`, `rodar_agente` não chamado.
  - `test_principal_prd_sem_senha_devolve_2` — `--ambiente prd` sem `GRAFANA_SENHA`/`GRAFANA_ADMIN_PASSWORD` → `2`.
- [ ] **Step 2: Rodar e ver falhar.**
- [ ] **Step 3: Escrever o prompt e implementar** `montar_prompt` e `principal` (+ `sys.exit(principal())`).
- [ ] **Step 4: Rodar e ver passar** → `OK` (todos os testes das 3 tasks).
- [ ] **Step 5: Commit** — `feat: orquestração e prompt do vigia de alertas`.

---

### Task 4: Agendador do Windows, documentação e verificação real em dev

**Files:**
- Create: `scripts/instalar-vigia.ps1`
- Modify: `README.md` (seção "Vigia de alertas" depois da seção de observabilidade da fase 8)
- Modify: `docs/deploy-oracle.md` (parágrafo: vigia em produção exige o túnel `ssh -L 3000:localhost:3000` aberto e `-Ambiente prd`)

**Interfaces:**
- Consumes: `python scripts\vigia_alertas.py --ambiente dev|prd` (Task 3).
- Produces: tarefa agendada `btc-monitor-vigia-<ambiente>`.

`instalar-vigia.ps1` — parâmetros `[ValidateSet('dev','prd')] $Ambiente = 'dev'`, `[switch] $Remover`, `[switch] $Agora` (roda uma vez em seguida):
- Resolve `doppler.exe` (`Get-Command doppler`, senão `$env:LOCALAPPDATA\Microsoft\WinGet\Packages\Doppler.doppler_Microsoft.Winget.Source_8wekyb3d8bbwe\doppler.exe`), `python.exe` (`Get-Command python`) e `claude` (`Get-Command claude`) e `gh` (`Get-Command gh`); falta algum → mensagem clara e `exit 1` (para o `gh`: "winget install GitHub.cli; gh auth login").
- Ação: `conhost.exe --headless "<doppler>" run --project cryptobot --config <Ambiente> -- "<python>" "<repo>\scripts\vigia_alertas.py" --ambiente <Ambiente>` (o `--headless` evita a janela piscando a cada 5 min), `WorkingDirectory = <repo>`.
- Gatilho: `New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 5)`.
- Configurações: `New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 40) -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries`; principal do usuário atual, `-LogonType Interactive` (só com usuário logado, sem guardar senha).
- `Register-ScheduledTask -TaskName "btc-monitor-vigia-$Ambiente" ... -Force`; `-Remover` → `Unregister-ScheduledTask -Confirm:$false`.
- Ao final imprime onde ficam `vigia.log`, `estado.json` e `logs\`.

- [ ] **Step 1: Escrever `instalar-vigia.ps1`** e conferir a sintaxe: `powershell -NoProfile -Command "$null = [System.Management.Automation.Language.Parser]::ParseFile('scripts\instalar-vigia.ps1', [ref]$null, [ref]$e); $e.Count"` → `0`.
- [ ] **Step 2: README e deploy-oracle** — o que o vigia faz, pré-requisitos (`gh` logado, Claude Code logado, Doppler), instalar/remover, onde ver logs, e as proibições do agente.
- [ ] **Step 3: Commit** — `feat: agendador do vigia de alertas e documentação`.
- [ ] **Step 4: Verificação real em dev — pedir OK da pessoa antes** (manda mensagem de verdade ao bot de dev e pode abrir PR). Com a stack de dev no ar, o app desligado (alerta "Coleta parada" ativo) e `gh auth status` OK: `.\scripts\instalar-vigia.ps1 -Ambiente dev -Agora`. Esperado: em até ~10 min, chega no bot de dev `🔎 Coleta parada (dev)` com `Sem PR. Próximo passo: ...` (subir o app), `estado.json` tem a chave, `trabalho\` vazio, nenhum PR aberto; na execução seguinte o log diz que não há disparo novo. Se algo falhar, depurar pelo `vigia.log` e pelo log do disparo, corrigir com teste, commit.
- [ ] **Step 5: Desinstalar ou manter** conforme a pessoa decidir (`-Remover`).
