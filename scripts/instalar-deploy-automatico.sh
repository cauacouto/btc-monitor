#!/usr/bin/env sh
# Liga o deploy automático na VM: um timer systemd que, a cada 2 min, sobe a main se o CI dela
# estiver verde (scripts/deploy_automatico.py). Rode na pasta do repositório, com o seu usuário:
#   ./scripts/instalar-deploy-automatico.sh       (pede sudo para gravar em /etc/systemd/system)
set -eu
cd "$(dirname "$0")/.."

REPO="$(pwd -P)"
USUARIO="$(id -un)"
DOPPLER="$(command -v doppler)" || { echo "doppler não encontrado: veja docs/deploy-oracle.md, passo 5"; exit 1; }
PYTHON="$(command -v python3)" || { echo "python3 não encontrado"; exit 1; }

# avisos, sem bloquear: o deploy funciona, mas sem eles você não fica sabendo dos resultados
nomes="$(doppler secrets --only-names 2> /dev/null || true)"
for v in OPS_TELEGRAM_BOT_TOKEN OPS_TELEGRAM_CHAT_ID; do
    echo "$nomes" | grep -qw "$v" || echo "aviso: $v não está no Doppler; os avisos de deploy não vão chegar"
done
docker info > /dev/null 2>&1 || echo "aviso: $USUARIO não fala com o Docker (está no grupo docker?)"

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
for unit in btc-monitor-deploy.service btc-monitor-deploy.timer; do
    sed -e "s|__USUARIO__|$USUARIO|g" -e "s|__REPO__|$REPO|g" \
        -e "s|__DOPPLER__|$DOPPLER|g" -e "s|__PYTHON__|$PYTHON|g" \
        "deploy/systemd/$unit" > "$tmp/$unit"
    sudo install -m 644 "$tmp/$unit" "/etc/systemd/system/$unit"
done

sudo systemctl daemon-reload
sudo systemctl enable --now btc-monitor-deploy.timer
echo
systemctl list-timers btc-monitor-deploy.timer --no-pager
echo
echo "Deploy automático ligado. A primeira rodada sobe a main atual e avisa no bot de ops."
echo "logs:   journalctl -u btc-monitor-deploy -f"
echo "pausar: sudo systemctl stop btc-monitor-deploy.timer   (religar: sudo systemctl start ...)"
