# Observability Agent (sensor AI agent)

Receives Grafana alert webhooks, fetches recent log context from Loki, and calls an LLM (OpenAI) to analyze why the alert fired.

## Build

```bash
mvn clean package -DskipTests
```

## Run locally

```bash
export LOKI_BASE_URL=http://localhost:3100   # if Loki runs locally
export OPENAI_API_KEY=sk-...
java -jar target/ecom-observability-agent-0.0.1-SNAPSHOT.jar
```

## Docker (via ecom-platform-docs)

From `ecom-platform-docs`:

```bash
docker compose up -d observability-agent --build
```

## Grafana webhook URL

Set the contact point URL to: **`http://observability-agent:8090/webhook/alert`**

## Configuration

| Env / property     | Default               | Description              |
|--------------------|-----------------------|--------------------------|
| `OPENAI_API_KEY`   | (empty)               | Required for LLM analysis |
| `OPENAI_MODEL`    | `gpt-4o-mini`        | OpenAI model             |
| `LOKI_BASE_URL`   | `http://loki:3100`   | Loki base URL            |
| `alert.analysis.enabled` | `true` | Set to `false` to disable |

See `ecom-platform-docs/observability/ALERT_LLM_ANALYSIS.md` for full flow and setup.

## Patch compile validation

After each `propose_code_fix`, the agent can copy the affected Maven module to a temp dir, apply the patch, and run **`mvn compile`** before opening a GitHub PR. Results are stored in the patch JSON under `validation`. Configure with `PATCH_VALIDATION_*` (see `application.yml` and `PROJECT.md` in the repo root).
