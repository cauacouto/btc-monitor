#!/usr/bin/env sh
# Atualiza a produção: roda na VM, na pasta do repositório.
#   ./scripts/deploy.sh          sobe o topo da main
#   ./scripts/deploy.sh <sha>    sobe exatamente esse commit da main (usado pelo deploy automático)
# Segredos vêm do Doppler (doppler run). Sem Doppler instalado, cai para um .env local.
# Saída: 0 ok, 1 erro, 2 SHA inválido, 3 o repo já está à frente do SHA pedido (nada a subir).
set -eu
cd "$(dirname "$0")/.."

# como root, a trava e os arquivos do .git ficariam do root e o deploy automático
# (que roda com o usuário normal) quebraria
if [ "$(id -u)" -eq 0 ]; then
    echo "não rode como root (nem com sudo): use o seu usuário, que está no grupo docker"
    exit 1
fi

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
# (a senha do Grafana só no modo completo, com o perfil observabilidade)
$COM_SEGREDOS sh -c '
falta=""
obrigatorios="DB_USER DB_PASSWORD TELEGRAM_BOT_TOKEN TELEGRAM_CHAT_ID"
case ",${COMPOSE_PROFILES:-}," in
    *,observabilidade,*) obrigatorios="$obrigatorios GRAFANA_ADMIN_PASSWORD" ;;
esac
for v in $obrigatorios; do
    eval "[ -n \"\${$v:-}\" ]" || falta="$falta $v"
done
[ -z "$falta" ] || { echo "faltam segredos:$falta"; exit 1; }
'

if [ "$#" -gt 0 ]; then
    git fetch -q origin main
    git merge --ff-only "$1"
    pedido="$(git rev-parse "$1^{commit}")"
    if [ "$(git rev-parse HEAD)" != "$pedido" ]; then
        # ex.: um deploy manual levou a VM a um commit mais novo enquanto este esperava a trava
        echo "HEAD já está à frente de $1: nada a subir"
        exit 3
    fi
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
