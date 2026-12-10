<#
.SYNOPSIS
  Registra (ou remove) o vigia de alertas no Agendador de Tarefas do Windows.

.DESCRIPTION
  A cada 5 minutos, com o usuário logado, roda:
    doppler run --project cryptobot --config <Ambiente> -- python scripts\vigia_alertas.py --ambiente <Ambiente>
  sem janela (conhost --headless). Em prd, o túnel `ssh -L 3000:localhost:3000 ubuntu@IP_DA_VM` precisa estar aberto.

.EXAMPLE
  .\scripts\instalar-vigia.ps1 -Ambiente dev -Agora
  .\scripts\instalar-vigia.ps1 -Ambiente prd
  .\scripts\instalar-vigia.ps1 -Ambiente dev -Remover
#>
param(
    [ValidateSet('dev', 'prd')] [string] $Ambiente = 'dev',
    [switch] $Remover,
    [switch] $Agora
)

$ErrorActionPreference = 'Stop'
$nomeTarefa = "btc-monitor-vigia-$Ambiente"

if ($Remover) {
    Unregister-ScheduledTask -TaskName $nomeTarefa -Confirm:$false -ErrorAction SilentlyContinue
    Write-Host "Tarefa $nomeTarefa removida."
    exit 0
}

function Find-Ferramenta([string] $nome, [string] $alternativa, [string] $dica) {
    $cmd = Get-Command $nome -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cmd) { return $cmd.Source }
    if ($alternativa -and (Test-Path $alternativa)) { return $alternativa }
    Write-Host "Não encontrei '$nome'. $dica" -ForegroundColor Red
    exit 1
}

$doppler = Find-Ferramenta 'doppler' "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\Doppler.doppler_Microsoft.Winget.Source_8wekyb3d8bbwe\doppler.exe" 'Instale: winget install Doppler.doppler; doppler login'
$python = Find-Ferramenta 'python' '' 'Instale o Python 3.12 e coloque no PATH.'
$null = Find-Ferramenta 'claude' '' 'Instale e faça login no Claude Code.'
$null = Find-Ferramenta 'gh' '' 'Instale e faça login: winget install GitHub.cli; gh auth login'
# Via cmd: no PowerShell 5.1 com ErrorActionPreference=Stop, qualquer saída do gh em stderr viraria exceção.
& cmd.exe /c "gh auth status >nul 2>&1"
if ($LASTEXITCODE -ne 0) {
    Write-Host "O gh não está logado. Rode: gh auth login" -ForegroundColor Red
    exit 1
}

$repo = Split-Path -Parent $PSScriptRoot
$script = Join-Path $repo 'scripts\vigia_alertas.py'
$argumentos = "--headless `"$doppler`" run --project cryptobot --config $Ambiente -- `"$python`" `"$script`" --ambiente $Ambiente"

$acao = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\conhost.exe" -Argument $argumentos -WorkingDirectory $repo
$gatilho = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 5)
$config = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 40) `
    -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
$usuario = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited

Register-ScheduledTask -TaskName $nomeTarefa -Action $acao -Trigger $gatilho -Settings $config -Principal $usuario `
    -Description "Vigia de alertas do btc-monitor ($Ambiente): investiga alertas do Grafana e abre PR." -Force | Out-Null

if ($Agora) { Start-ScheduledTask -TaskName $nomeTarefa }

$pasta = Join-Path $env:LOCALAPPDATA 'btc-monitor\vigia'
Write-Host "Tarefa $nomeTarefa registrada (a cada 5 min, só com você logado)."
Write-Host "Log geral:       $pasta\vigia.log"
Write-Host "Disparos vistos: $pasta\estado.json"
Write-Host "Log por alerta:  $pasta\logs\"
Write-Host "Remover:         .\scripts\instalar-vigia.ps1 -Ambiente $Ambiente -Remover"
