#!/usr/bin/env bash
set -euo pipefail

# Usage:
#   sudo ./install-service.sh <serviceName> <port> <jarName> [extraEnvFile]
#
# Example:
#   sudo ./install-service.sh auth 8081 auth-service.jar
#   sudo ./install-service.sh account1 8082 account-service.jar
#
# This script:
# - installs Java 17
# - downloads jar from gs://fintech-artifacts-$PROJECT_ID/<jarName> into /opt/fintech/
# - creates /etc/fintech/<serviceName>.env (you must edit to set values)
# - creates /etc/systemd/system/<serviceName>.service and enables it

SERVICE="${1:?serviceName required}"
PORT="${2:?port required}"
JAR="${3:?jarName required}"

PROJECT_ID="$(curl -sf -H 'Metadata-Flavor: Google' http://metadata.google.internal/computeMetadata/v1/project/project-id)"

apt-get update -y
apt-get install -y openjdk-17-jre-headless google-cloud-cli

mkdir -p /opt/fintech
gsutil cp "gs://fintech-artifacts-${PROJECT_ID}/${JAR}" "/opt/fintech/${JAR}"

mkdir -p /etc/fintech
ENV_FILE="/etc/fintech/${SERVICE}.env"

if [[ ! -f "${ENV_FILE}" ]]; then
  cat > "${ENV_FILE}" <<EOF
# Env for ${SERVICE}
PORT=${PORT}

# Use Secret Manager references OR plain env values for dev:
# Example (Secret Manager reference):
# SECRET_JWT_SECRET=projects/${PROJECT_ID}/secrets/jwt-secret/versions/1
# SECRET_MONITOR_KEY=projects/${PROJECT_ID}/secrets/monitor-key/versions/1
#
# Example (plain env):
# JWT_SECRET=change-me
# MONITOR_KEY=change-me

# For Auth bootstrap admin:
# ADMIN_CURP=XXXXXXXXXXXXXXXXXX
# ADMIN_PASSWORD=UserPass123!

# For Gateway:
# AUTH_URL=http://10.0.0.2:8081
# ACCOUNT_URLS=http://10.0.0.3:8082,http://10.0.0.4:8082

# For Account:
# TX_EVENTS_TOPIC=tx-events

# For Transaction:
# TX_EVENTS_SUB=tx-events-sub
# TX_CONFIRMED_TOPIC=tx-confirmed

# For Audit:
# AUDIT_SUB_EVENTS=tx-events-audit-sub
# AUDIT_SUB_CONFIRMED=tx-confirmed-audit-sub
# GCS_LOG_BUCKET=fintech-logs-${PROJECT_ID}
EOF
fi

UNIT="/etc/systemd/system/${SERVICE}.service"
cat > "${UNIT}" <<EOF
[Unit]
Description=Fintech ${SERVICE}
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
WorkingDirectory=/opt/fintech
EnvironmentFile=${ENV_FILE}
ExecStart=/usr/bin/java -jar /opt/fintech/${JAR}
Restart=always
RestartSec=2

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now "${SERVICE}.service"

echo "OK. Edita ${ENV_FILE} si hace falta y reinicia: sudo systemctl restart ${SERVICE}.service"
