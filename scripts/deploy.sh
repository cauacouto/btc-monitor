#!/usr/bin/env sh
# Atualiza a produção com o que está na main: roda na VM, na pasta do repositório.
#   ./scripts/deploy.sh
# Segredos vêm do Doppler (doppler run). Sem Doppler instalado, cai para um .env local.
set -eu
cd "$(dirname "$0")/.."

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

git pull --ff-only
$COM_SEGREDOS docker compose -f docker-compose.prod.yml up -d --build
# imagens antigas da app se acumulam a cada deploy
docker image prune -f > /dev/null
docker compose -f docker-compose.prod.yml ps
echo
echo "logs: docker compose -f docker-compose.prod.yml logs -f app"
