# CodeBase-Vikas — Project Documentation

This document describes the **CodeBase-Vikas** workspace: a microservice e-commerce **research platform** with a full **observability stack** and an **LLM-powered observability agent** that diagnoses Grafana alerts and can propose (and optionally publish) code fixes.

For a **directory tree of the observability-agent** and a **deep dive on the two LLM agents** (diagnosis vs remediation), see [CODE_STRUCTURE_AND_AGENTS.md](CODE_STRUCTURE_AND_AGENTS.md).

---

## Table of contents

1. [Purpose and research angle](#1-purpose-and-research-angle)
2. [Repository layout](#2-repository-layout)
3. [Microservices platform](#3-microservices-platform)
4. [Observability stack](#4-observability-stack)
5. [Observability agent (`ecom-observability-agent`)](#5-observability-agent-ecom-observability-agent)
6. [Codebase knowledge graph](#6-codebase-knowledge-graph)
7. [Automated remediation and artifacts](#7-automated-remediation-and-artifacts)
8. [GitHub pull requests (optional)](#8-github-pull-requests-optional)
9. [Configuration reference](#9-configuration-reference)
10. [Operational quick start](#10-operational-quick-start)
11. [Related documentation](#11-related-documentation)

---

## 1. Purpose and research angle

The project combines:

- **Distributed systems practice**: Spring Boot microservices, Eureka discovery, Config Server, API Gateway, Feign, Resilience4j, database-per-service (H2 for dev).
- **Modern observability**: OpenTelemetry via the OpenTelemetry Collector, OTLP HTTP to Loki (logs), Prometheus (metrics), Tempo (traces), Grafana (dashboards and alerting).
- **AI-assisted operations**: A dedicated **observability-agent** service receives **Grafana alert webhooks**, uses **OpenAI function calling** to query **Loki** and **Prometheus**, inspect a **static codebase graph**, and optionally **read Java source** mounted into the container to produce **diagnosis** and **remediation** (JSON patches; optional **GitHub PRs**).

This supports research and demos around **alert-to-root-cause** and **alert-to-code-fix** workflows with realistic service boundaries.

---

## 2. Repository layout

| Path | Role |
|------|------|
| `ecom-platform-docs/` | **Orchestration hub**: `docker-compose.yml`, observability configs, BMAD/product/architecture docs |
| `ecom-discovery-server/` | Eureka service registry |
| `ecom-config-server/` | Spring Cloud Config (native configs per service) |
| `ecom-api-gateway/` | Spring Cloud Gateway — single entrypoint |
| `ecom-user-service/` | Users |
| `ecom-product-service/` | Product catalog |
| `ecom-inventory-service/` | Stock reservations |
| `ecom-order-service/` | Orders, cart, checkout (calls inventory & payment) |
| `ecom-payment-service/` | Payments |
| `ecom-notification-service/` | Notifications / events |
| `ecom-observability-agent/` | **Spring Boot app**: Grafana webhook → LLM + tools |
| `Codebase-Graph.json` | **Exported graph** (nodes/relationships) for LLM context |
| `Readme Files/` | Legacy/supplementary readme notes |

The **compose file** lives under `ecom-platform-docs/` and builds each service from its sibling directory.

---

## 3. Microservices platform

### 3.1 Architecture style

- **Microservices** with **client-side discovery** (Eureka).
- **Synchronous REST** (OpenFeign) for core flows; **Kafka** may be referenced in order flows (local Kafka is not always running in compose).
- **Circuit breakers** (Resilience4j) on cross-service calls.
- **Database per service** (H2 in-memory in typical dev/docker profiles).

### 3.2 Service topology (high level)

```
                    Discovery Server (Eureka) :8761
                              │
         Config Server :8888  │  API Gateway :8080
                              │
         ┌────────────────────┼────────────────────────────────┐
         │                    │                                │
    Business services (register with Eureka, various ports)    │
    user:8084  product:8081  inventory:8082  order:8083      │
    payment:8085  notification:8086                           │
```

### 3.3 Ports (default Docker Compose)

| Service | Port |
|---------|------|
| API Gateway | 8080 |
| Product | 8081 |
| Inventory | 8082 |
| Order | 8083 |
| User | 8084 |
| Payment | 8085 |
| Notification | 8086 |
| Discovery | 8761 |
| Config | 8888 |
| Observability agent | 8090 |
| Grafana | 3000 |
| Prometheus | 9090 |
| Loki | 3100 |
| Tempo | 3200 |
| OTLP (collector) | 4317 (gRPC), 4318 (HTTP) |

### 3.4 Startup order

1. Discovery Server  
2. Config Server  
3. API Gateway  
4. Business services (can start in parallel once dependencies are healthy)

Detailed inter-service Feign calls and patterns are documented in `ecom-platform-docs/architecture.md`.

---

## 4. Observability stack

Defined in `ecom-platform-docs/docker-compose.yml` under the observability section.

| Component | Purpose |
|-----------|---------|
| **OpenTelemetry Collector** | Receives OTLP from apps (`http/protobuf` on `:4318`), forwards to backends |
| **Prometheus** | Metrics (Docker-based discovery / file config in `observability/prometheus.yml`) |
| **Loki** | Log aggregation (`observability/loki-config.yml`) |
| **Tempo** | Trace storage (`observability/tempo-config.yml`) |
| **Grafana** | Dashboards, alerting, datasource provisioning |
| **Promtail** | Ships Docker/container logs to Loki (`observability/promtail-config.yml`) |

Application services set (typical):

- `OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318`
- `OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf`
- `OTEL_SERVICE_NAME=<service-name>`

Logs ingested into Loki often carry labels such as `job=docker-logs` and `service=<service-name>` for use in LogQL and Grafana alert rules.

---

## 5. Observability agent (`ecom-observability-agent`)

### 5.1 Role

A **Spring Boot 3** service that:

1. Exposes a **Grafana-compatible webhook** endpoint.
2. On each **firing** alert (subject to filters), runs an **agentic loop** with **OpenAI** and **function tools** to investigate.
3. Optionally runs a **second phase** for **code remediation** when source mounts and patch output are available.

### 5.2 HTTP API

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/webhook/alert` | Grafana alert webhook (JSON body). Returns `200` immediately; analysis runs **asynchronously**. |
| `GET` | `/webhook/alert` | Short help text |

**Grafana contact point URL** (inside Docker network):

`http://observability-agent:8090/webhook/alert`

### 5.3 Concurrency and limits

- **Semaphore** (default **2** slots): avoids overloading OpenAI when many alerts arrive.
- **`MAX_ALERTS_PER_WEBHOOK`**: processes up to **3** firing alerts per webhook payload.
- **Phase 1** (`runAgentLoop`): up to **10** LLM iterations with diagnosis tools.
- **Phase 2** (`runRemediationLoop`): up to **8** iterations with remediation tools.

### 5.4 Alert filtering (`shouldSkipAlert`)

Alerts are **skipped** (no LLM run) when:

- `alertname` is **`DatasourceNoData`** or **`DatasourceError`** (Grafana internal noise).
- The `service` label is **missing**, or **whitespace**, or names an **ignored infrastructure** service:  
  `loki`, `observability-agent`, `promtail`, `grafana`, `prometheus`, `tempo`, `otel-collector`.

This keeps analysis focused on **application** microservices.

### 5.5 Phase 1 — Diagnosis tools (`GrafanaToolExecutor`)

When `OPENAI_API_KEY` is set and `alert.analysis.enabled` is true, the model can call:

| Tool | Purpose |
|------|---------|
| `query_loki_logs` | LogQL against Loki (recent time window, configurable limit) |
| `query_prometheus` | PromQL against Prometheus |
| `list_loki_label_values` | Label discovery (e.g. `service`) |
| `list_services` | Services seen in Loki |
| `get_service_health` | `up` metric style health checks |
| `get_service_code_structure` | *(If graph loaded)* Structure of a service from the graph |
| `get_class_details` | *(If graph loaded)* Class/method/call relationships |
| `trace_call_chain` | *(If graph loaded)* Call chain from a name |

**Graph tools are only registered** if `Codebase-Graph.json` loaded successfully at startup.

### 5.6 Phase 2 — Remediation tools

Runs **after** Phase 1 if **`isCodeFixAvailable()`** is true: both **`SourceCodeService`** (mounted source under `base-path`) and **`CodeFixService`** (writable patch directory) must be available.

| Tool | Purpose |
|------|---------|
| `read_source_file` | Read Java source under `src/main/java` via `service` + relative `file_path` |
| `list_source_files` | List `.java` files under a directory (walk depth up to 10) |
| `propose_code_fix` | Writes a JSON patch via `CodeFixService.writePatch` |

The remediation prompt instructs the model to use **exact** snippets for `original_code`/`patched_code` and to call `propose_code_fix` at least once when a fix is appropriate.

---

## 6. Codebase knowledge graph

- **File**: `Codebase-Graph.json` (repo root).  
- **Loader**: `CodebaseGraphService` — parses `nodes` and `relationships`, indexes by name/label, exposes queries for the LLM.
- **Mount**: In Docker, the graph is mounted read-only at `CODEBASE_GRAPH_PATH` (default `/data/Codebase-Graph.json`).

The graph mirrors the **Java/project structure** (classes, folders, relationships) so the agent can relate **logs and metrics** to **code structure** without scraping GitHub at runtime.

---

## 7. Automated remediation and artifacts

### 7.1 JSON patches

`CodeFixService` writes one JSON file per `propose_code_fix` call, including:

- `generated_at`, `service`, `file_path`, `root_cause`, `explanation`
- `original_code`, `patched_code`
- `validation` — result of **patch compile validation** (see §7.3): `status` (`skipped` | `passed` | `failed`), `ran`, `success`, `summary`, `log_tail`

Default output directory: `CODEFIX_OUTPUT_PATH` (default `/patches`). In Compose, this is a **named volume** `patches-output` unless you change it to a bind mount.

### 7.2 Source code mapping

`SourceCodeService` maps logical names like `order-service` to directories such as `ecom-order-service` under `SOURCE_CODE_BASE_PATH` (default `/sources`). Paths passed to tools are **relative to `src/main/java`**.

### 7.3 Patch compile validation (before GitHub PR)

`PatchBuildValidationService` **simulates** the fix on a **temporary copy** of the affected Maven module:

1. Copies `pom.xml`, `src/`, and optional `mvnw` / `.mvn` from the mounted service into a temp directory.
2. Applies the same snippet replacement as the proposed patch.
3. Runs **`mvn -q -DskipTests compile`** (configurable timeout, default 600s).
4. Writes results into the patch JSON (`validation.log_tail` contains Maven output tail on failure).

**GitHub PR gating:** If GitHub PR integration is enabled, a PR is **not** opened when validation **ran** and **failed** (compile error). If validation is **skipped** (e.g. disabled, or Maven unavailable and `PATCH_VALIDATION_LENIENT_MAVEN=true`), the PR step is still allowed.

The Docker image for `observability-agent` includes **JDK + Maven** so validation can run in-container. A named volume **`maven-repo-cache`** mounts `/root/.m2` to cache dependencies between runs.

---

## 8. GitHub pull requests (optional)

If `GITHUB_PR_ENABLED=true` and credentials are set, after the patch JSON is written—and **after compile validation passes or is skipped** (see §7.3)—the **`GithubPrService`** can:

1. Resolve the file path in the repo (`{ecom-*-service}/src/main/java/...`).
2. Create a branch `observability-agent/<service>-<file>-<timestamp>-<id>`.
3. Fetch the **file from GitHub** on that branch, apply the snippet replacement (so the PR matches **remote** default branch content, not only local mounts).
4. Commit and open a **pull request** for human review.

Environment variables:

- `GITHUB_PR_ENABLED`, `GITHUB_TOKEN`, `GITHUB_REPOSITORY` (`owner/repo`), `GITHUB_DEFAULT_BRANCH`, optional `GITHUB_API_BASE_URL`.

---

## 9. Configuration reference

### Observability agent (`application.yml` + env)

| Property / env | Default | Description |
|----------------|---------|-------------|
| `server.port` | `8090` | HTTP port |
| `alert.analysis.enabled` | `true` | Disable to skip LLM pipeline |
| `OPENAI_API_KEY` | — | Required for analysis |
| `OPENAI_MODEL` | `gpt-4o-mini` | OpenAI model |
| `LOKI_BASE_URL` | `http://loki:3100` | Loki base URL |
| `PROMETHEUS_BASE_URL` | `http://prometheus:9090` | Prometheus base URL |
| `GRAFANA_BASE_URL` | `http://grafana:3000` | Reference / future use |
| `CODEBASE_GRAPH_PATH` | `/data/Codebase-Graph.json` | Path to graph JSON |
| `SOURCE_CODE_BASE_PATH` | `/sources` | Root for mounted service sources |
| `CODEFIX_OUTPUT_PATH` | `/patches` | JSON patch output directory |
| `PATCH_VALIDATION_ENABLED` | `true` | Run `mvn compile` on patched copy before PR |
| `PATCH_VALIDATION_LENIENT_MAVEN` | `true` | If Maven missing, skip validation (do not block PR) |
| `PATCH_VALIDATION_TIMEOUT` | `600` | Seconds for Maven |
| `PATCH_VALIDATION_M2` | `/root/.m2/repository` | Local Maven repo (Docker default) |
| `GITHUB_PR_ENABLED` | `true` | Enable GitHub PR creation (needs `GITHUB_TOKEN` + `GITHUB_REPOSITORY`) |
| `GITHUB_TOKEN` | — | PAT with repo + PR permissions |
| `GITHUB_REPOSITORY` | — | `owner/repo` |
| `GITHUB_DEFAULT_BRANCH` | `main` | PR base (fallback resolution) |

---

## 10. Operational quick start

### Build the observability agent

```bash
cd ecom-observability-agent
mvn clean package -DskipTests
```

### Run full stack (from `ecom-platform-docs`)

Prerequisites: Docker, sibling service folders as in `docker-compose.yml`, and optionally `OPENAI_API_KEY` in `.env`.

```bash
cd ecom-platform-docs
docker compose up -d --build
```

### Grafana webhook

Configure contact point: `http://observability-agent:8090/webhook/alert`

### View LLM output

```bash
docker logs -f observability-agent 2>&1 | grep -E "Alert LLM Analysis|Code Fix Result|GitHub"
```

---

## 11. Related documentation

| Document | Content |
|----------|---------|
| `ecom-platform-docs/README.md` | BMAD artifacts, ports, quick start |
| `ecom-platform-docs/architecture.md` | Detailed architecture, Feign matrix, patterns |
| `ecom-platform-docs/product-brief.md` | Product / research framing |
| `ecom-platform-docs/prd.md` | Requirements |
| `ecom-platform-docs/observability/ALERT_LLM_ANALYSIS.md` | Alert → LLM flow |
| `ecom-observability-agent/README.md` | Agent build/run and webhook URL |
| `CODE_STRUCTURE_AND_AGENTS.md` | Repo layout, agent package map, Phase 1 & 2 agents in detail |
| Per-service `README.md` | Individual service notes |

---

## Document history

- **Purpose**: Single high-level reference for the **CodeBase-Vikas** monorepo-style workspace: microservices, observability, and LLM-based diagnosis/remediation.
