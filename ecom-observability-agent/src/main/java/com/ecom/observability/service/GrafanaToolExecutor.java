package com.ecom.observability.service;

import com.ecom.observability.config.AlertAnalysisProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Executes observability tool calls on behalf of the LLM agent.
 * Each method maps to an OpenAI function the LLM can invoke.
 */
@Component
public class GrafanaToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(GrafanaToolExecutor.class);

    private final AlertAnalysisProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final CodebaseGraphService codebaseGraph;
    private final SourceCodeService sourceCode;
    private final CodeFixService codeFix;

    public GrafanaToolExecutor(AlertAnalysisProperties properties, RestTemplate restTemplate,
                               ObjectMapper objectMapper, CodebaseGraphService codebaseGraph,
                               SourceCodeService sourceCode, CodeFixService codeFix) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.codebaseGraph = codebaseGraph;
        this.sourceCode = sourceCode;
        this.codeFix = codeFix;
    }

    public String executeTool(String toolName, JsonNode args) {
        try {
            return switch (toolName) {
                case "query_loki_logs" -> queryLokiLogs(args);
                case "query_prometheus" -> queryPrometheus(args);
                case "list_loki_label_values" -> listLokiLabelValues(args);
                case "list_services" -> listServices();
                case "get_service_health" -> getServiceHealth(args);
                case "get_service_code_structure" -> codebaseGraph.getServiceStructure(args.path("service").asText());
                case "get_class_details" -> codebaseGraph.getClassDetails(args.path("class_name").asText());
                case "trace_call_chain" -> codebaseGraph.traceCallChain(args.path("name").asText());
                case "read_source_file" -> sourceCode.readSourceFile(
                        args.path("service").asText(), args.path("file_path").asText());
                case "list_source_files" -> sourceCode.listSourceFiles(
                        args.path("service").asText(), args.path("directory").asText(""));
                case "propose_code_fix" -> codeFix.writePatch(
                        args.path("service").asText(),
                        args.path("file_path").asText(),
                        args.path("original_code").asText(),
                        args.path("patched_code").asText(),
                        args.path("explanation").asText(),
                        args.path("root_cause").asText(""));
                default -> "Unknown tool: " + toolName;
            };
        } catch (Exception e) {
            log.debug("Tool {} failed: {}", toolName, e.getMessage());
            return "Tool error: " + e.getMessage();
        }
    }

    /**
     * Query Loki for log lines using LogQL.
     * Args: logql (string, required), limit (int, default 20)
     */
    private String queryLokiLogs(JsonNode args) {
        String logql = args.path("logql").asText();
        int limit = args.path("limit").asInt(20);
        if (logql.isBlank()) return "Error: logql is required";

        String baseUrl = properties.getLoki().getBaseUrl().replaceAll("/$", "");
        long endNs = System.currentTimeMillis() * 1_000_000;
        long startNs = endNs - (30 * 60 * 1_000_000_000L); // last 30 min

        String url = baseUrl + "/loki/api/v1/query_range?query="
            + java.net.URLEncoder.encode(logql, StandardCharsets.UTF_8)
            + "&start=" + startNs + "&end=" + endNs + "&limit=" + limit;

        String body = restTemplate.getForObject(URI.create(url), String.class);
        return extractLogLines(body);
    }

    /**
     * Query Prometheus using PromQL.
     * Args: promql (string, required)
     */
    private String queryPrometheus(JsonNode args) {
        String promql = args.path("promql").asText();
        if (promql.isBlank()) return "Error: promql is required";

        String baseUrl = properties.getPrometheus().getBaseUrl().replaceAll("/$", "");
        String url = baseUrl + "/api/v1/query?query="
            + java.net.URLEncoder.encode(promql, StandardCharsets.UTF_8);

        String body = restTemplate.getForObject(URI.create(url), String.class);
        return truncate(body, 3000);
    }

    /**
     * List values of a Loki label (e.g. "service", "job").
     * Args: label (string, required)
     */
    private String listLokiLabelValues(JsonNode args) {
        String label = args.path("label").asText();
        if (label.isBlank()) return "Error: label name is required";

        String baseUrl = properties.getLoki().getBaseUrl().replaceAll("/$", "");
        String url = baseUrl + "/loki/api/v1/label/" + label + "/values";

        String body = restTemplate.getForObject(URI.create(url), String.class);
        return truncate(body, 2000);
    }

    /**
     * List all services (values of the "service" label in Loki).
     */
    private String listServices() {
        String baseUrl = properties.getLoki().getBaseUrl().replaceAll("/$", "");
        String url = baseUrl + "/loki/api/v1/label/service/values";
        String body = restTemplate.getForObject(URI.create(url), String.class);
        return truncate(body, 2000);
    }

    /**
     * Get health/up status of a service from Prometheus.
     * Args: service (string, required)
     */
    private String getServiceHealth(JsonNode args) {
        String service = args.path("service").asText();
        if (service.isBlank()) return "Error: service name is required";

        String baseUrl = properties.getPrometheus().getBaseUrl().replaceAll("/$", "");
        String promql = String.format("up{job=\"%s\"}", service);
        String url = baseUrl + "/api/v1/query?query="
            + java.net.URLEncoder.encode(promql, StandardCharsets.UTF_8);

        String body = restTemplate.getForObject(URI.create(url), String.class);
        return truncate(body, 2000);
    }

    private String extractLogLines(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode result = root.path("data").path("result");
            if (!result.isArray()) return "(no streams)";

            List<String> lines = new ArrayList<>();
            for (JsonNode stream : result) {
                String labels = stream.path("stream").toString();
                JsonNode values = stream.path("values");
                if (values.isArray()) {
                    for (JsonNode entry : values) {
                        if (entry.isArray() && entry.size() >= 2) {
                            lines.add("[" + labels + "] " + entry.get(1).asText());
                        }
                    }
                }
            }
            if (lines.isEmpty()) return "(no matching log lines)";
            String joined = String.join("\n", lines);
            return truncate(joined, 4000);
        } catch (Exception e) {
            return "(parse error: " + e.getMessage() + ")";
        }
    }

    private String truncate(String s, int max) {
        if (s == null) return "(empty)";
        return s.length() <= max ? s : s.substring(0, max) + "\n...(truncated)";
    }

    public boolean isCodeFixAvailable() {
        return sourceCode.isAvailable() && codeFix.isAvailable();
    }

    /**
     * Returns the OpenAI function/tool definitions for Phase 1 (diagnosis).
     */
    public List<Map<String, Object>> getToolDefinitions() {
        List<Map<String, Object>> tools = new ArrayList<>(List.of(
            toolDef("query_loki_logs",
                "Query Loki for log lines using LogQL. Use this to search for errors, warnings, or specific patterns in service logs.",
                Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "logql", Map.of("type", "string", "description", "LogQL query, e.g. {job=\"docker-logs\",service=\"order-service\"} |= \"ERROR\""),
                        "limit", Map.of("type", "integer", "description", "Max lines to return (default 20, max 50)")
                    ),
                    "required", List.of("logql")
                )),
            toolDef("query_prometheus",
                "Query Prometheus using PromQL for metrics like error rates, latency, or resource usage.",
                Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "promql", Map.of("type", "string", "description", "PromQL query, e.g. rate(http_server_requests_seconds_count{status=~\"5..\"}[5m])")
                    ),
                    "required", List.of("promql")
                )),
            toolDef("list_loki_label_values",
                "List all values for a given Loki label (e.g. 'service', 'job', 'filename').",
                Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "label", Map.of("type", "string", "description", "The label name, e.g. 'service'")
                    ),
                    "required", List.of("label")
                )),
            toolDef("list_services",
                "List all services currently sending logs to Loki.",
                Map.of("type", "object", "properties", Map.of())),
            toolDef("get_service_health",
                "Check if a service is up/healthy using Prometheus 'up' metric.",
                Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "service", Map.of("type", "string", "description", "Service/job name in Prometheus")
                    ),
                    "required", List.of("service")
                ))
        ));

        if (codebaseGraph.isLoaded()) {
            tools.add(toolDef("get_service_code_structure",
                "Get the code structure (classes, interfaces, methods, call relationships) of a microservice from the codebase graph. Use to understand what code runs in a service.",
                Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "service", Map.of("type", "string", "description",
                            "Service name, e.g. 'order-service', 'inventory-service', 'payment-service'. Available: ecom-api-gateway, ecom-config-server, ecom-discovery-server, ecom-inventory-service, ecom-notification-service, ecom-order-service, ecom-payment-service, ecom-product-service, ecom-user-service")
                    ),
                    "required", List.of("service")
                )));
            tools.add(toolDef("get_class_details",
                "Get detailed info about a Java class: its methods, what it calls, who calls it, and imports. Use to drill into a specific class that appears in error logs.",
                Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "class_name", Map.of("type", "string", "description", "Class name, e.g. 'OrderService', 'ExternalServiceClient', 'InventoryController'")
                    ),
                    "required", List.of("class_name")
                )));
            tools.add(toolDef("trace_call_chain",
                "Trace the outgoing call chain from a method or class (BFS up to depth 3). Use to understand cascading dependencies when an error propagates.",
                Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "name", Map.of("type", "string", "description", "Method or class name to trace from, e.g. 'checkout', 'ExternalServiceClient'")
                    ),
                    "required", List.of("name")
                )));
        }

        return tools;
    }

    /**
     * Returns the OpenAI function/tool definitions for Phase 2 (remediation).
     */
    public List<Map<String, Object>> getRemediationToolDefinitions() {
        List<Map<String, Object>> tools = new ArrayList<>();

        tools.add(toolDef("read_source_file",
            "Read a Java source file from a service. Returns the full file contents. Use to see the actual code before proposing a fix.",
            Map.of(
                "type", "object",
                "properties", Map.of(
                    "service", Map.of("type", "string", "description",
                        "Service name, e.g. 'payment-service', 'order-service'"),
                    "file_path", Map.of("type", "string", "description",
                        "Path relative to src/main/java, e.g. 'com/ecom/payment/service/PaymentService.java'")
                ),
                "required", List.of("service", "file_path")
            )));

        tools.add(toolDef("list_source_files",
            "List Java source files in a service directory. Use to discover file paths before reading them.",
            Map.of(
                "type", "object",
                "properties", Map.of(
                    "service", Map.of("type", "string", "description",
                        "Service name, e.g. 'payment-service', 'order-service'"),
                    "directory", Map.of("type", "string", "description",
                        "Subdirectory relative to src/main/java (optional, e.g. 'com/ecom/payment/service')")
                ),
                "required", List.of("service")
            )));

        tools.add(toolDef("propose_code_fix",
            "Submit a proposed code fix. Provide the original code snippet and the patched version with an explanation. This writes a JSON patch file for human review.",
            Map.of(
                "type", "object",
                "properties", Map.of(
                    "service", Map.of("type", "string", "description", "Service name"),
                    "file_path", Map.of("type", "string", "description",
                        "Path relative to src/main/java"),
                    "original_code", Map.of("type", "string", "description",
                        "The original code snippet that needs to be changed (enough context to locate it uniquely)"),
                    "patched_code", Map.of("type", "string", "description",
                        "The fixed version of the code snippet"),
                    "explanation", Map.of("type", "string", "description",
                        "Why this change fixes the issue"),
                    "root_cause", Map.of("type", "string", "description",
                        "Brief description of the root cause this fix addresses")
                ),
                "required", List.of("service", "file_path", "original_code", "patched_code", "explanation")
            )));

        if (codebaseGraph.isLoaded()) {
            tools.add(toolDef("get_class_details",
                "Get detailed info about a Java class: its methods, what it calls, who calls it. Use to understand surrounding code before proposing a fix.",
                Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "class_name", Map.of("type", "string", "description", "Class name, e.g. 'PaymentService'")
                    ),
                    "required", List.of("class_name")
                )));
        }

        return tools;
    }

    private static Map<String, Object> toolDef(String name, String description, Map<String, Object> parameters) {
        return Map.of(
            "type", "function",
            "function", Map.of(
                "name", name,
                "description", description,
                "parameters", parameters
            )
        );
    }
}
