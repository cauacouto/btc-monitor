#!/usr/bin/env sh
# Atualiza a produção: roda na VM, na pasta do repositório.
#   ./scripts/deploy.sh          sobe o topo da main
#   ./scripts/deploy.sh <sha>    sobe exatamente esse commit da main (usado pelo deploy automático)
# Segredos vêm do Doppler (doppler run). Sem Doppler instalado, cai para um .env local.
set -eu
cd "$(dirname "$0")/.."

if [ "$#" -gt 0 ]; then
    case "$1" in
        ''|*[!0-9a-f]*) echo "SHA inválido: $1"; exit 2 ;;
    esac
    if [ "${#1}" -lt 7 ] || [ "${#1}" -gt 40 ]; then
        echo "SHA inválido: $1"; exit 2
    fi
fi

# deploy manual e automático nunca rodam ao mesmo tempo: quem chega depois espera
if command -v flock > /dev/null 2>&1; then
    exec 9> .git/deploy.lock
    flock 9
else
    echo "aviso: flock não instalado, deploy sem trava"
fi

if command -v doppler > /dev/null 2>&1; then
    COM_SEGREDOS="doppler run --"
elif [ -f .env ]; then
    echo "Doppler não instalado: usando o .env local"
    set -a; . ./.env; set +a
    COM_SEGREDOS=""
else
    echo "sem Doppler e sem .env: veja docs/deploy-oracle.md"
    exit 1
fi

# para antes de subir se faltar algum segredo obrigatório
$COM_SEGREDOS sh -c '
falta=""
for v in DB_USER DB_PASSWORD TELEGRAM_BOT_TOKEN TELEGRAM_CHAT_ID GRAFANA_ADMIN_PASSWORD; do
    eval "[ -n \"\${$v:-}\" ]" || falta="$falta $v"
done
[ -z "$falta" ] || { echo "faltam segredos:$falta"; exit 1; }
'

if [ "$#" -gt 0 ]; then
    git fetch -q origin main
    git merge --ff-only "$1"
else
    git pull --ff-only
fi
$COM_SEGREDOS docker compose -f docker-compose.prod.yml up -d --build
# imagens antigas da app se acumulam a cada deploy
docker image prune -f > /dev/null
# o cache de build também cresce a cada deploy: guarda só a última semana
docker builder prune -f --filter until=168h > /dev/null
docker compose -f docker-compose.prod.yml ps
echo
echo "logs: docker compose -f docker-compose.prod.yml logs -f app"
