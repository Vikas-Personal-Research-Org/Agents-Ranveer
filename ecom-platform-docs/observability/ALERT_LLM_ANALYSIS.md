# Alert webhook → LLM analysis

The **observability-agent** (`ecom-observability-agent`) receives Grafana alert webhooks and optionally:

1. **Parse** the alert payload (title, message, labels).
2. **Fetch recent ERROR logs** from Loki (last 15 min), optionally filtered by the `service` label from the alert.
3. **Call OpenAI** with a prompt that includes the alert summary + log excerpt and ask: *"Why might this be happening? Suggest checks or fixes."*
4. **Log** the LLM response in notification-service logs.

This gives you “Grafana context” (logs from Loki) without running a separate Grafana MCP server; the service pulls the data and sends it to the LLM.

## Grafana webhook URL

In Grafana → **Alerting** → **Contact points** → your Webhook, set:

**URL:** `http://observability-agent:8090/webhook/alert`

(Grafana and observability-agent are on the same Docker network.)

## Enable LLM analysis

1. **Set an OpenAI API key** for the observability-agent:
   - Export before starting: `export OPENAI_API_KEY=sk-...`
   - Or add to a `.env` file in `ecom-platform-docs` (Compose loads it automatically).

2. **Start the agent:** `docker compose up -d observability-agent` (or start the full stack).

3. When an alert fires (or you send a test notification from Grafana), check agent logs:
   ```bash
   docker logs observability-agent 2>&1 | grep -E "Alert webhook|Alert LLM analysis"
   ```

## Configuration (optional)

| Env / property           | Default               | Description                    |
|--------------------------|-----------------------|--------------------------------|
| `OPENAI_API_KEY`         | (empty)               | If set, LLM analysis is run.   |
| `OPENAI_MODEL`           | `gpt-4o-mini`         | OpenAI model name.             |
| `LOKI_BASE_URL`          | `http://loki:3100`    | Loki base URL for log queries. |
| `alert.analysis.enabled` | `true`                | Set to `false` to disable.     |

## Flow

```
Grafana alert fires
  → POST to observability-agent http://observability-agent:8090/webhook/alert
  → 200 OK (immediate)
  → Async: query Loki for recent ERROR logs (optional: by service from alert labels)
  → Async: POST to OpenAI with alert + logs, get analysis
  → Log: "Alert LLM analysis: <text>"
```
