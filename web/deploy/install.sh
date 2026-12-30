#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
test "$(id -u)" = 0
sh deploy/bootstrap-node.sh
/usr/bin/node -e 'if (+process.versions.node.split(".")[0]<24) throw Error("Node 24 requerido")'
install -d -m 755 /opt/trackmaster /opt/trackmaster/agent /opt/trackmaster/src/assistant /etc/trackmaster
install -m 644 package*.json /opt/trackmaster/
install -m 644 agent/*.ts /opt/trackmaster/agent/
install -m 644 src/assistant/engine.ts /opt/trackmaster/src/assistant/
install -m 644 src/beneficios.json /opt/trackmaster/src/
install -m 644 deploy/trackmaster.service deploy/trackmaster.timer deploy/trackmaster-health.service /etc/systemd/system/
if ! test -f /etc/trackmaster/config.json; then
  install -m 644 agent/config.example.json /etc/trackmaster/config.json
fi
cd /opt/trackmaster
npm ci --omit=dev --ignore-scripts --no-audit --no-fund
systemctl daemon-reload
echo "Completa /etc/trackmaster/config.json y agent.json antes de iniciar el temporizador."
