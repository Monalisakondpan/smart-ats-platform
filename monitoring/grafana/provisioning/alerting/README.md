# Grafana alerting: intentionally empty

Alert rules live in Prometheus (`monitoring/alerts.yml`, tested by `monitoring/alerts.test.yml`),
so they can be unit-tested with promtool and reviewed like code. Grafana only shows them
("Alerts firing" on the dashboard).

This folder exists because Grafana logs an error at startup when it is missing.
