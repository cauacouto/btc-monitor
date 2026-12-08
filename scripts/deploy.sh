#!/usr/bin/env sh
# Atualiza a produção com o que está na main: roda na VM, na pasta do repositório.
#   ./scripts/deploy.sh
set -eu
cd "$(dirname "$0")/.."

[ -f .env ] || { echo "falta o .env (copie de .env.example e preencha)"; exit 1; }

git pull --ff-only
docker compose -f docker-compose.prod.yml up -d --build
# imagens antigas da app se acumulam a cada deploy
docker image prune -f > /dev/null
docker compose -f docker-compose.prod.yml ps
echo
echo "logs: docker compose -f docker-compose.prod.yml logs -f app"
