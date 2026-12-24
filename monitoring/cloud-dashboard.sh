#!/usr/bin/env bash
# Writes target/grafana-cloud.json: the same dashboard, ready to import into Grafana Cloud.
# There the metrics are sent by the app instead of being collected, so there is no "up" metric.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p target
sed -e 's/"uid": "prometheus"/"uid": "grafanacloud-prom"/' \
    -e 's/up{job=\\"ledger\\"}/sum(ledger_transfers_total) >= bool 0/' \
    monitoring/grafana/dashboards/ledger.json > target/grafana-cloud.json
echo "Import target/grafana-cloud.json in Grafana Cloud: Dashboards > New > Import"
