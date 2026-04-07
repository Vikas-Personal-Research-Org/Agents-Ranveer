# Code Structure and AI Agents

This document describes how the **CodeBase-Vikas** workspace is organized, how the **observability-agent** implements two sequential LLM agents (diagnosis, then remediation), and how the **ablation study variants** are structured for research evaluation. For deployment and env vars, see [PROJECT.md](PROJECT.md).

---

## Table of Contents

1. [Repository Layout](#1-repository-layout)
2. [Observability-Agent Module Structure](#2-observability-agent-module-structure)
3. [Agent 1 — SRE / Diagnosis Agent (Phase 1)](#3-agent-1--sre--diagnosis-agent-phase-1)
4. [Agent 2 — Code Remediation Agent (Phase 2)](#4-agent-2--code-remediation-agent-phase-2)
5. [Cross-Cutting Concerns](#5-cross-cutting-concerns)
6. [Mental Model: Two Agents, One Executor](#6-mental-model-two-agents-one-executor)
7. [Research: Ablation Study Variants](#7-research-ablation-study-variants)
8. [Running Each Variant](#8-running-each-variant)
9. [Evaluation Framework](#9-evaluation-framework)
10. [Related Reading](#10-related-reading)

---

## 1. Repository Layout

The workspace groups multiple independent **Maven modules** (each its own Spring Boot app) plus shared docs, orchestration, and research ablation variants.

```
CodeBase-Vikas/
├── Codebase-Graph.json                          # Static graph (nodes + relationships) for codebase-aware tools
├── PROJECT.md                                   # Platform + agent overview and configuration
├── CODE_STRUCTURE_AND_AGENTS.md                 # This file
│
├── ecom-platform-docs/                          # Docker Compose + observability configs + BMAD docs
│   ├── docker-compose.yml                       # All microservices + observability stack + observability-agent
│   ├── architecture.md                          # Service topology, ports, Feign matrix
│   ├── observability/                           # Prometheus, Loki, Tempo, Grafana, OTel, Promtail YAML
│   └── …                                        # product-brief, prd, epics, etc.
│
│── ── FULL SYSTEM (Baseline) ──────────────────────────────────────────────────────────
├── ecom-observability-agent/                    # LLM + Grafana MCP + CodeGraph  ← FULL SYSTEM
│
│── ── ABLATION VARIANTS (Research) ────────────────────────────────────────────────────
├── ecom-observability-agent-LLM-CodeGraph/      # LLM + CodeGraph only           ← VARIANT A
├── ecom-observability-agent-LLM-GrafanaMCP/     # LLM + Grafana MCP only         ← VARIANT B
│
│── ── MICROSERVICES ───────────────────────────────────────────────────────────────────
├── ecom-discovery-server/
├── ecom-config-server/
├── ecom-api-gateway/
├── ecom-user-service/
├── ecom-product-service/
├── ecom-inventory-service/
├── ecom-order-service/
├── ecom-payment-service/
├── ecom-notification-service/
└── Readme Files/                                # Supplementary notes
```

Each **`ecom-*-service`** (and gateway/config/discovery) follows the standard Spring layout:

```
<module>/
├── pom.xml
├── Dockerfile
├── src/main/java/…/            # Controllers, services, clients, config
├── src/main/resources/
│   ├── application.yml
│   └── …
└── src/test/java/…             # Unit/integration tests (where present)
```

---

## 2. Observability-Agent Module Structure

All Java code lives under **`com.ecom.observability`**. The same package structure exists in all three variants — only the tool availability and system prompts differ.

```
ecom-observability-agent/src/main/java/com/ecom/observability/
├── ObservabilityAgentApplication.java    # Spring Boot entrypoint, @EnableAsync
├── controller/
│   └── AlertWebhookController.java       # POST /webhook/alert (Grafana), GET info
├── config/
│   └── AlertAnalysisProperties.java      # @ConfigurationProperties(prefix = "alert")
└── service/
    ├── AlertWebhookService.java           # Orchestrates both agents + OpenAI HTTP calls
    ├── GrafanaToolExecutor.java           # Tool name → Loki/Prometheus/graph/source/patch
    ├── CodebaseGraphService.java          # Loads Codebase-Graph.json, graph queries
    ├── SourceCodeService.java             # Read/list Java under mounted /sources
    ├── CodeFixService.java                # JSON patch file + validation + GitHub handoff
    ├── PatchBuildValidationService.java   # Temp copy + mvn compile before PR
    └── GithubPrService.java              # GitHub REST: branch, commit, PR
```

**Resources**

- `src/main/resources/application.yml` — ports, `alert.*`, `codebase.graph.path`, `source.code.base-path`, `codefix`, `patch.validation`, `github.*`

**Runtime flow (high level)**

1. **AlertWebhookController** receives the webhook body and calls **`AlertWebhookService.analyzeAlertAsync`** (async).
2. **AlertWebhookService** parses JSON, filters alerts, then runs **Phase 1** (`runAgentLoop`) and optionally **Phase 2** (`runRemediationLoop`).
3. **GrafanaToolExecutor** executes every tool the model requests (Loki, Prometheus, graph, files, `propose_code_fix`).
4. **CodeFixService** persists patches, runs **PatchBuildValidationService**, then **GithubPrService** when configured.

---

## 3. Agent 1 — SRE / Diagnosis Agent (Phase 1)

### 3.1 Role

The first agent acts as an **SRE / observability investigator**. It receives the **Grafana alert context** (title, status, labels, summary message) and must **use tools** to gather evidence, then produce a **structured written analysis** (root cause, code paths, blast radius, next steps).

It does **not** modify source code in this phase.

### 3.2 When it runs

- A **firing** alert is present in the webhook payload.
- `alert.analysis.enabled` is true and `OPENAI_API_KEY` is set.
- The alert passes **filtering** (see below).
- A **semaphore** allows the run (default: at most **2** concurrent analyses).

### 3.3 Alert Filtering

Before Phase 1, alerts may be **skipped**:

| Condition | Reason |
|-----------|--------|
| `alertname` is `DatasourceNoData` or `DatasourceError` | Grafana internal / datasource noise |
| `service` label missing or blank | Cannot target an app service |
| `service` is `loki`, `grafana`, `prometheus`, `tempo`, `otel-collector`, `promtail`, `observability-agent` | Infrastructure, not business microservices |

Up to **3** firing alerts are processed per webhook (`MAX_ALERTS_PER_WEBHOOK`).

### 3.4 Implementation: `runAgentLoop`

- **System prompt** embeds a **fixed architecture summary** (services, key classes, REST/Kafka dependencies) and a workflow appropriate to the variant's available tools.
- **Rules** in the prompt: finish within about **7 tool rounds**, batch tools when possible, synthesize after 3–4 rounds, **always** ground answers in tool output (no pure guessing).
- **User message** includes alert title, status, labels, and message.
- **Loop** (max **10** iterations, `MAX_AGENT_ITERATIONS`):
  - Call OpenAI **with tools** (`getToolDefinitions()`), except the **last** iteration uses **`callOpenAINoTools`**: an extra user nudge asks for the final analysis without new tool calls.
  - If the model returns **`tool_calls`**, each call is executed via **`GrafanaToolExecutor.executeTool`**, results are appended as **`role: tool`** messages, and the loop continues.
  - If the model returns **normal assistant content** (`finish_reason` not `tool_calls`), that text is the **Phase 1 output** and the loop ends.
- **Failure modes**: LLM HTTP failure → `"(LLM call failed)"`; max iterations → `"(agent exhausted iterations)"`.

### 3.5 Tools Available in Phase 1 (`getToolDefinitions`)

**Grafana / Runtime tools** (Loki + Prometheus):

| Tool | Responsibility |
|------|----------------|
| `query_loki_logs` | LogQL to Loki (`query_range`, ~30 min window, truncated output) |
| `query_prometheus` | Instant PromQL |
| `list_loki_label_values` | Discover label values (e.g. `service`) |
| `list_services` | Services seen in Loki |
| `get_service_health` | Uses Prometheus `up` for a job/service name |

**Codebase Graph tools** (only if `CodebaseGraphService` loaded `Codebase-Graph.json`):

| Tool | Responsibility |
|------|----------------|
| `get_service_code_structure` | High-level structure for a named microservice |
| `get_class_details` | Methods, callers, callees, imports for a class name |
| `trace_call_chain` | BFS call chain from a method/class name (depth 3) |

### 3.6 Output

The final assistant text is logged as:

`=== Alert LLM Analysis [<service>] ===`

That string is passed **verbatim** into Phase 2 as context.

---

## 4. Agent 2 — Code Remediation Agent (Phase 2)

### 4.1 Role

The second agent acts as a **senior Java developer**. It receives the **Phase 1 analysis** plus the **alert service name and labels**. It must **locate real source files**, read them, and submit a **minimal, evidence-based patch** via the `propose_code_fix` tool.

### 4.2 When it runs

Phase 2 runs only if **`GrafanaToolExecutor.isCodeFixAvailable()`** is true:

- **`SourceCodeService`**: base path exists (e.g. `/sources` with mounted modules).
- **`CodeFixService`**: patch output directory is writable.

It runs **once per processed firing alert**, immediately after Phase 1 for that alert.

### 4.3 Implementation: `runRemediationLoop`

- **System prompt** defines the job: `list_source_files` → `read_source_file` → optional `get_class_details` → **`propose_code_fix`**.
- **Rules**: minimal fix; `original_code` must be an **exact** snippet from `read_source_file`; `patched_code` is the replacement; must call **`propose_code_fix` at least once** when a code fix exists.
- **User message** includes service, labels, and the full **Phase 1 analysis** block.
- **Loop** (max **8** iterations, `MAX_FIX_ITERATIONS`).

### 4.4 Tools Available in Phase 2 (`getRemediationToolDefinitions`)

| Tool | Responsibility | All variants |
|------|----------------|:---:|
| `read_source_file` | Read Java under `src/main/java` (truncated at 8k chars) | ✅ |
| `list_source_files` | List `.java` files under a subtree (walk depth 10) | ✅ |
| `propose_code_fix` | Delegates to **`CodeFixService.writePatch`** | ✅ |
| `get_class_details` | Same as Phase 1 — **only if** graph loaded | Varies by variant |

### 4.5 What `propose_code_fix` Triggers (Automation Chain)

`CodeFixService.writePatch`:

1. Runs **`PatchBuildValidationService.validatePatch`**: temp copy of `pom.xml` + `src`, apply snippet, **`mvn compile`** (unless disabled / lenient skip).
2. Writes **`patch_*.json`** including `validation` (`status`, `summary`, `log_tail`, …).
3. If **GitHub PR** is enabled **and** validation did not fail: **`GithubPrService`** creates branch, commits file, opens PR.

---

## 5. Cross-Cutting Concerns

### 5.1 OpenAI API

- **`AlertWebhookService.callOpenAI`** builds the chat-completions JSON: `model`, `messages`, optional `tools`, `max_tokens` (2000).
- Phase 1 uses **`callOpenAIWithTools`** / **`callOpenAINoTools`**; Phase 2 uses **`callOpenAI`** with a boolean for tools on the last turn.

### 5.2 Configuration Binding

- **`AlertAnalysisProperties`** maps `alert.loki`, `alert.prometheus`, `alert.grafana`, `alert.openai`, `alert.analysis` from `application.yml`.
- Other settings (`codebase`, `source`, `codefix`, `patch`, `github`) are injected with **`@Value`** on individual services.

### 5.3 Service Name → Directory

**`SourceCodeService`** maps logical names (e.g. `order-service`) to folder names (`ecom-order-service`) under the source base path. This mapping is reused for validation paths and GitHub repo-relative paths.

---

## 6. Mental Model: Two Agents, One Executor

| Aspect | Phase 1 (SRE) | Phase 2 (Remediation) |
|--------|----------------|-----------------------|
| **Goal** | Explain alert using observability + graph | Propose concrete Java change |
| **Primary data** | Loki, Prometheus, graph | Mounted source files |
| **Max iterations** | 10 | 8 |
| **Tool set** | Diagnosis tools (varies by variant) | Read/list + `propose_code_fix` (+ optional graph) |
| **Side effects** | None | JSON patch, optional compile check, optional GitHub PR |

Both phases share **`GrafanaToolExecutor`**: a single **switch** on `toolName` dispatches to Loki, Prometheus, graph, source, or patch logic.

---

## 7. Research: Ablation Study Variants

To evaluate the **marginal contribution of each component**, the system was ablated into three experimental conditions. Each condition is a standalone, deployable Spring Boot module.

### 7.1 The 3×N Research Matrix

The paper evaluates each condition across multiple LLM models:

| Label | Condition | Module | Phase 1 Tools | Phase 2 Tools |
|-------|-----------|--------|---------------|---------------|
| **A** | **LLM + CodeGraph** | `ecom-observability-agent-LLM-CodeGraph` | `get_service_code_structure`, `get_class_details`, `trace_call_chain` | `read/list/propose` + `get_class_details` |
| **B** | **LLM + Grafana MCP** | `ecom-observability-agent-LLM-GrafanaMCP` | `query_loki_logs`, `query_prometheus`, `list_loki_label_values`, `list_services`, `get_service_health` | `read/list/propose` only |
| **C** | **LLM + Grafana MCP + CodeGraph** | `ecom-observability-agent` | All 8 tools | `read/list/propose` + `get_class_details` |

For each LLM model tested (GPT-4, Claude Opus, etc.), all three conditions are run against the same fault injection suite, producing a **Diagnostic Accuracy table** and a **Remediation Accuracy table**.

### 7.2 What Was Changed Per Variant

**All variants share** the exact same files for:
- `CodebaseGraphService.java` — graph loading and query logic
- `SourceCodeService.java` — source file reading
- `CodeFixService.java` — patch writing and build validation
- `GithubPrService.java` — PR creation
- `PatchBuildValidationService.java` — mvn compile check
- `AlertWebhookController.java` — webhook receiver
- `AlertAnalysisProperties.java` — config binding
- `application.yml` — all configuration

**Only two files differ** between variants:

| File | What changes |
|------|-------------|
| `GrafanaToolExecutor.java` | `getToolDefinitions()` and `getRemediationToolDefinitions()` return different tool lists |
| `AlertWebhookService.java` | System prompt for Phase 1 is rewritten to match the available tools (e.g. no mention of Loki if Loki tools are absent) |

### 7.3 Condition A: LLM + CodeGraph (`ecom-observability-agent-LLM-CodeGraph`)

**What it has:**
- Static codebase knowledge — class structures, method signatures, call chains

**What it lacks:**
- Runtime evidence — no logs, no metrics

**Key change in `GrafanaToolExecutor.java`:**

```java
// Phase 1 tool list — Grafana tools removed entirely
public List<Map<String, Object>> getToolDefinitions() {
    List<Map<String, Object>> tools = new ArrayList<>();  // starts empty

    if (codebaseGraph.isLoaded()) {
        tools.add(toolDef("get_service_code_structure", ...));
        tools.add(toolDef("get_class_details", ...));
        tools.add(toolDef("trace_call_chain", ...));
    }

    return tools;  // no Loki/Prometheus tools
}
```

**Key change in `AlertWebhookService.java` system prompt:**

- Tells the LLM it has **no runtime logs or metrics**
- Workflow steps reference only graph tools (steps 1–4)
- Instructs LLM to acknowledge when lacking runtime evidence

### 7.4 Condition B: LLM + Grafana MCP (`ecom-observability-agent-LLM-GrafanaMCP`)

**What it has:**
- Runtime observability — logs from Loki, metrics from Prometheus

**What it lacks:**
- Static code knowledge — no class structure, no call chain tracing

**Key change in `GrafanaToolExecutor.java`:**

```java
// Phase 1 tool list — CodeGraph block removed
public List<Map<String, Object>> getToolDefinitions() {
    List<Map<String, Object>> tools = new ArrayList<>(List.of(
        toolDef("query_loki_logs", ...),
        toolDef("query_prometheus", ...),
        toolDef("list_loki_label_values", ...),
        toolDef("list_services", ...),
        toolDef("get_service_health", ...)
    ));
    // codebaseGraph.isLoaded() block removed — no graph tools

    return tools;
}

// Phase 2 tool list — get_class_details removed
public List<Map<String, Object>> getRemediationToolDefinitions() {
    List<Map<String, Object>> tools = new ArrayList<>();
    tools.add(toolDef("read_source_file", ...));
    tools.add(toolDef("list_source_files", ...));
    tools.add(toolDef("propose_code_fix", ...));
    // codebaseGraph.isLoaded() block removed

    return tools;
}
```

**Key change in `AlertWebhookService.java` system prompt:**

- Tells the LLM it has **no codebase structure tools**
- Workflow steps reference only Loki/Prometheus tools
- Remediation prompt removes the `get_class_details` step

### 7.5 Condition C: LLM + Grafana MCP + CodeGraph (`ecom-observability-agent`) — Full System

All 8 Phase 1 tools available. Both Grafana MCP and CodeGraph tools are registered. This is the unmodified original module and serves as the **upper-bound baseline** in the ablation study.

---

## 8. Running Each Variant

Each variant is a self-contained Spring Boot app with its own `Dockerfile`. To run a specific variant, point the `observability-agent` Docker Compose service at the variant's build context.

### 8.1 Docker Compose — Swapping the Agent

In `ecom-platform-docs/docker-compose.yml`, the agent is defined as:

```yaml
observability-agent:
  build:
    context: ../ecom-observability-agent   # ← change this line per experiment
    dockerfile: Dockerfile
  container_name: observability-agent
  ports:
    - "8090:8090"
  volumes:
    - ../Codebase-Graph.json:/data/Codebase-Graph.json:ro
    - ../ecom-order-service:/sources/ecom-order-service:ro
    # ... all service mounts
    - patches-output:/patches
  environment:
    LOKI_BASE_URL: http://loki:3100
    PROMETHEUS_BASE_URL: http://prometheus:9090
    OPENAI_API_KEY: ${OPENAI_API_KEY:-}
    CODEBASE_GRAPH_PATH: /data/Codebase-Graph.json
    SOURCE_CODE_BASE_PATH: /sources
    CODEFIX_OUTPUT_PATH: /patches
```

To run a condition, change **only** the `context` line:

| Label | Condition | `context` value |
|-------|-----------|----------------|
| **A** | LLM + CodeGraph | `../ecom-observability-agent-LLM-CodeGraph` |
| **B** | LLM + Grafana MCP | `../ecom-observability-agent-LLM-GrafanaMCP` |
| **C** | LLM + Grafana MCP + CodeGraph (full) | `../ecom-observability-agent` |

### 8.2 Running an Experiment

```bash
# 1. Set your API key
export OPENAI_API_KEY=sk-...

# 2. Edit docker-compose.yml context line to target the desired variant

# 3. Start the full stack
docker-compose -f ecom-platform-docs/docker-compose.yml up -d --build

# 4. Wait for all services to be healthy (~60s)
docker-compose -f ecom-platform-docs/docker-compose.yml ps

# 5. Inject a fault into a microservice (e.g. trigger an alert)
# e.g. manually cause a 500 error, or stop a downstream service

# 6. The agent receives the Grafana webhook automatically and runs
#    Watch the output:
docker logs observability-agent -f

# 7. Collect results (patch JSON files + log output)
docker cp observability-agent:/patches ./results/variant-name/

# 8. Tear down before switching variant
docker-compose -f ecom-platform-docs/docker-compose.yml down
```

### 8.3 Switching Between Models

To test different LLM backends (GPT-4, Claude Opus, Gemini), the model is configured via environment variable — no code changes needed:

```bash
# In .env or exported before docker-compose up
OPENAI_API_KEY=sk-...
OPENAI_MODEL=gpt-4o              # or: gpt-4o-mini, claude-opus-4-5, etc.
```

This means each cell in the **3 (conditions) × N (models) research matrix** is produced by:
1. Setting the right `OPENAI_MODEL` env var
2. Pointing `context` at the right variant module
3. Running the fault injection suite
4. Collecting `/patches/*.json` output

---

## 9. Evaluation Framework

### 9.1 Overview

Each condition is evaluated across **15–20 injected faults**, run **3 times each** (to account for LLM non-determinism), producing two accuracy tables and one end-to-end success table.

### 9.2 Fault Injection Scenarios

Faults are manually injected into the microservices to create **known ground-truth incidents**:

| Fault Type | Example | Affected Service |
|------------|---------|-----------------|
| Timeout | Add `Thread.sleep(6000)` in a Feign client call | order-service |
| Null pointer | Remove null check on response body | payment-service |
| Missing annotation | Remove `@Transactional` | inventory-service |
| Broken dependency URL | Wrong port in Feign client config | order-service |
| Missing error handling | Remove try/catch around external call | notification-service |

For each fault, the **ground truth** is documented: root cause, affected class/method, and correct fix.

### 9.3 Scoring Rubric

Each agent output is scored by an **LLM-as-judge** (a separate model from the one being evaluated), with human validation on a 30% subset.

**Table 1 — Diagnostic Accuracy** (Phase 1 output scored 0–1 per dimension):

| Dimension | What it measures |
|-----------|-----------------|
| Root cause identification | Did it correctly identify the injected fault? |
| Service localization | Did it name the correct service(s)? |
| Evidence grounding | Are claims backed by actual log/metric/code quotes? |
| Blast radius accuracy | Did it correctly identify downstream impact? |
| Actionability | Are next steps concrete and relevant? |

**Table 2 — Remediation Accuracy** (Phase 2 output scored 0–1 per dimension):

| Dimension | What it measures |
|-----------|-----------------|
| Correct file targeted | Did it modify the right file? |
| Fix correctness | Does the patch actually resolve the injected fault? |
| Minimality | Is the change minimal (no unnecessary edits)? |
| Build passes | Does `PatchBuildValidationService` report success? |
| No regressions | Does the fix break anything else? |

**Table 3 — End-to-End Success Rate** (per condition/model cell):

- Percentage of faults where the system **correctly diagnosed AND produced a build-passing, correct fix**
- This is the headline metric for the paper abstract

### 9.4 Computing a Cell Value

```
Diagnostic score  = mean(5 dimension scores across all fault runs)   → 0.0 to 1.0
Remediation score = mean(5 dimension scores across all fault runs)   → 0.0 to 1.0
E2E success rate  = (# fully correct runs) / (total runs)            → 0% to 100%
```

Run each fault **3 times per condition** and report mean ± std deviation to capture LLM variance.

---

## 10. Related Reading

- [PROJECT.md](PROJECT.md) — ports, Docker Compose, env vars, observability stack
- [ecom-platform-docs/architecture.md](ecom-platform-docs/architecture.md) — microservice design
- [ecom-observability-agent/README.md](ecom-observability-agent/README.md) — build and webhook URL
- [ecom-platform-docs/observability/ALERT_LLM_ANALYSIS.md](ecom-platform-docs/observability/ALERT_LLM_ANALYSIS.md) — original alert → LLM flow notes
