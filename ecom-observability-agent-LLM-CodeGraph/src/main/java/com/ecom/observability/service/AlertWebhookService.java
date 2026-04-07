package com.ecom.observability.service;

import com.ecom.observability.config.AlertAnalysisProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.*;
import java.util.concurrent.Semaphore;

@Service
public class AlertWebhookService {

    private static final Logger log = LoggerFactory.getLogger(AlertWebhookService.class);
    private static final int MAX_AGENT_ITERATIONS = 10;
    private static final int MAX_FIX_ITERATIONS = 8;
    private static final int MAX_ALERTS_PER_WEBHOOK = 3;
    private static final Semaphore ANALYSIS_SLOTS = new Semaphore(2);
    private static final Set<String> IGNORED_SERVICES = Set.of(
        "loki", "observability-agent", "promtail", "grafana", "prometheus", "tempo", "otel-collector"
    );

    private final AlertAnalysisProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final GrafanaToolExecutor toolExecutor;

    public AlertWebhookService(AlertAnalysisProperties properties, RestTemplate restTemplate,
                                ObjectMapper objectMapper, GrafanaToolExecutor toolExecutor) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.toolExecutor = toolExecutor;
    }

    @Async
    public void analyzeAlertAsync(String webhookBody) {
        if (webhookBody == null || webhookBody.isBlank()) return;
        if (!properties.getAnalysis().isEnabled()) return;
        if (properties.getOpenai().getApiKey().isBlank()) {
            log.info("Alert analysis skipped: OPENAI_API_KEY not set");
            return;
        }
        if (!ANALYSIS_SLOTS.tryAcquire()) {
            log.info("Alert analysis skipped: too many analyses in progress");
            return;
        }

        try {
            JsonNode payload = objectMapper.readTree(webhookBody);
            String title = payload.path("title").asText("(no title)");
            String message = payload.path("message").asText("");
            String status = payload.path("status").asText("");
            JsonNode alerts = payload.path("alerts");
            if (alerts.isArray() && alerts.size() > 0) {
                int analyzed = 0;
                int skippedByFilter = 0;
                for (JsonNode alertNode : alerts) {
                    if (analyzed >= MAX_ALERTS_PER_WEBHOOK) break;
                    String alertStatus = alertNode.path("status").asText(status);
                    if (!"firing".equalsIgnoreCase(alertStatus)) {
                        continue;
                    }
                    Map<String, String> alertLabels = toLabelMap(alertNode.path("labels"));
                    if (shouldSkipAlert(alertLabels)) {
                        skippedByFilter++;
                        log.debug("Alert skipped by filter: {}", alertLabels);
                        continue;
                    }
                    String alertMessage = alertNode.path("annotations").path("summary").asText(message);
                    String service = alertLabels.getOrDefault("service", "unknown-service");
                    String analysis = runAgentLoop(title, alertStatus, alertMessage, alertLabels);
                    log.info("=== Alert LLM Analysis [{}] ===\n{}", service, analysis);

                    if (toolExecutor.isCodeFixAvailable()) {
                        String fixResult = runRemediationLoop(analysis, service, alertLabels);
                        log.info("=== Code Fix Result [{}] ===\n{}", service, fixResult);
                    }

                    analyzed++;
                }

                if (analyzed == 0 && skippedByFilter > 0) {
                    log.info("All {} firing alert(s) skipped by filter (DatasourceError/NoData, infra services, or missing service label).", skippedByFilter);
                } else if (analyzed == 0) {
                    log.info("No firing alerts in webhook payload; skipping analysis.");
                } else if (alerts.size() > MAX_ALERTS_PER_WEBHOOK) {
                    log.info("Analyzed {} firing alerts out of {} total alerts (cap={}).",
                        analyzed, alerts.size(), MAX_ALERTS_PER_WEBHOOK);
                }
            } else {
                Map<String, String> alertLabels = toLabelMap(payload.path("labels"));
                String analysis = runAgentLoop(title, status, message, alertLabels);
                log.info("=== Alert LLM Analysis ===\n{}", analysis);

                if (toolExecutor.isCodeFixAvailable()) {
                    String service = alertLabels.getOrDefault("service", "unknown-service");
                    String fixResult = runRemediationLoop(analysis, service, alertLabels);
                    log.info("=== Code Fix Result [{}] ===\n{}", service, fixResult);
                }
            }
        } catch (Exception e) {
            log.warn("Alert analysis failed: {}", e.getMessage());
        } finally {
            ANALYSIS_SLOTS.release();
        }
    }

    /**
     * Agentic loop: send alert context + tools to OpenAI, execute any tool calls,
     * feed results back, repeat until LLM gives a final text answer (or max iterations).
     */
    private String runAgentLoop(String title, String status, String message, Map<String, String> alertLabels) {
        // ABLATION VARIANT: LLM + CodeGraph only (no Grafana/Loki/Prometheus)
        String systemPrompt = """
            You are an SRE / observability AI agent for an e-commerce microservices platform.
            A Grafana alert has fired. You have tools to query the codebase graph to investigate
            the code structure, class relationships, and call chains of the affected services.
            You do NOT have access to runtime logs or metrics — you must rely on the alert context
            and the static codebase graph to perform your analysis.

            === CODEBASE ARCHITECTURE ===
            Services (10 microservices, all Spring Boot, running in Docker):

            Service Dependency Map:
              api-gateway → routes to all backend services
              config-server → centralized config (Spring Cloud Config)
              discovery-server → Eureka service registry
              order-service → calls inventory-service (reserveStock, releaseStock)
              order-service → calls payment-service (processPayment)
              order-service → calls notification-service (sendOrderNotification)
              order-service → publishes Kafka events (OrderEvent)
              inventory-service → standalone, manages stock levels
              payment-service → standalone, processes payments
              notification-service → consumes Kafka OrderEvents, sends notifications
              product-service → standalone, manages products & categories
              user-service → standalone, manages users & JWT auth

            Key Classes:
              [order-service] OrderController (checkout, cancelOrder, trackOrder), OrderService,
                ExternalServiceClient (reserveInventory, processPayment, releaseInventory, publishOrderEvent),
                CartController, CartService, OrderEventProducer
              [inventory-service] InventoryController (reserveStock, releaseStock, checkLowStock), InventoryService
              [payment-service] PaymentController (processPayment, refundPayment), PaymentService
              [notification-service] NotificationController (sendNotification, handleOrderEvent), NotificationService
              [product-service] ProductController (CRUD, search, filterByPriceRange), CategoryController, ProductService
              [user-service] UserController (register, login), UserService, JwtService

            Communication: REST (order→inventory, order→payment, order→notification), Kafka (order→notification), Eureka discovery

            === YOUR WORKFLOW ===
            1. Use get_service_code_structure to understand the code in the affected service.
            2. Use get_class_details to drill into specific classes that might be involved based on the alert.
            3. Use trace_call_chain to understand cascading dependencies when errors propagate.
            4. If the error involves inter-service calls, also check the upstream/downstream service code structure.
               E.g. if order-service has errors, also check inventory-service or payment-service code.
            5. After gathering data, provide a concise analysis:
               - Root cause hypothesis (what is likely failing and why, based on code structure)
               - Which code path is involved (classes, methods)
               - Affected service(s) and any cascading impact
               - 2-3 concrete steps to fix or investigate further

            IMPORTANT RULES:
            - You MUST provide your final analysis within 7 tool-call rounds. Don't over-investigate.
            - Batch related tool calls together when possible.
            - After 3-4 rounds of investigation, synthesize your findings even if you could explore more.
            - Use codebase tools to understand WHY the code might be failing based on its structure.
            - Base your analysis on the alert context and code structure — acknowledge when you lack runtime evidence.""";

        String userPrompt = String.format(
            "Alert fired:\n  Title: %s\n  Status: %s\n  Labels: %s\n\nMessage:\n%s\n\nPlease investigate using the available tools and explain why this alert is firing.",
            title, status, alertLabels, message
        );

        // Build conversation messages
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt));
        messages.add(Map.of("role", "user", "content", userPrompt));

        for (int i = 0; i < MAX_AGENT_ITERATIONS; i++) {
            boolean lastIteration = (i == MAX_AGENT_ITERATIONS - 1);
            JsonNode response = lastIteration
                ? callOpenAINoTools(messages)
                : callOpenAIWithTools(messages);
            if (response == null) return "(LLM call failed)";

            JsonNode choice = response.path("choices").path(0);
            JsonNode assistantMessage = choice.path("message");
            String finishReason = choice.path("finish_reason").asText("");

            messages.add(jsonNodeToMap(assistantMessage));

            if ("tool_calls".equals(finishReason)) {
                JsonNode toolCalls = assistantMessage.path("tool_calls");
                for (JsonNode toolCall : toolCalls) {
                    String toolId = toolCall.path("id").asText();
                    String toolName = toolCall.path("function").path("name").asText();
                    String argsStr = toolCall.path("function").path("arguments").asText("{}");

                    log.info("Agent iteration {}/{}: calling {} with args: {}", i + 1, MAX_AGENT_ITERATIONS, toolName, argsStr);

                    JsonNode args;
                    try {
                        args = objectMapper.readTree(argsStr);
                    } catch (Exception e) {
                        args = objectMapper.createObjectNode();
                    }

                    String toolResult = toolExecutor.executeTool(toolName, args);
                    messages.add(Map.of(
                        "role", "tool",
                        "tool_call_id", toolId,
                        "content", toolResult
                    ));
                }
            } else {
                String content = assistantMessage.path("content").asText("(no content)");
                return content;
            }
        }

        return "(agent exhausted iterations)";
    }

    /**
     * Phase 2: Given the Phase 1 analysis, read actual source code and propose a fix.
     */
    private String runRemediationLoop(String analysis, String service, Map<String, String> alertLabels) {
        String systemPrompt = """
            You are a senior Java developer acting as an automated code remediation agent.
            You have just received a root-cause analysis from an SRE agent about a failing microservice.

            Your job:
            1. Use list_source_files to find the relevant source files in the affected service.
            2. Use read_source_file to read the actual Java code that is failing.
            3. Use get_class_details if you need to understand class relationships.
            4. Write a concrete code fix using propose_code_fix.

            RULES:
            - ONLY fix the actual bug or missing error handling — don't refactor unrelated code.
            - The original_code in propose_code_fix must be an EXACT snippet from the file (copy-paste from read_source_file output).
            - The patched_code must be the corrected version of that same snippet.
            - Keep fixes minimal and focused. Prefer adding error handling, null checks, timeouts, or circuit breaker config.
            - You MUST call propose_code_fix at least once before finishing.
            - If you determine no code fix is possible (e.g. the issue is infrastructure, config, or external), say so in your final response.
            - Complete your work within 5 tool-call rounds.""";

        String userPrompt = String.format(
            "The following alert fired for service '%s' (labels: %s).\n\n"
            + "=== ROOT CAUSE ANALYSIS ===\n%s\n\n"
            + "Please read the relevant source code and propose a code fix using propose_code_fix.",
            service, alertLabels, analysis
        );

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt));
        messages.add(Map.of("role", "user", "content", userPrompt));

        for (int i = 0; i < MAX_FIX_ITERATIONS; i++) {
            boolean lastIteration = (i == MAX_FIX_ITERATIONS - 1);
            JsonNode response = lastIteration
                ? callOpenAI(messages, false, toolExecutor.getRemediationToolDefinitions())
                : callOpenAI(messages, true, toolExecutor.getRemediationToolDefinitions());
            if (response == null) return "(remediation LLM call failed)";

            JsonNode choice = response.path("choices").path(0);
            JsonNode assistantMessage = choice.path("message");
            String finishReason = choice.path("finish_reason").asText("");

            messages.add(jsonNodeToMap(assistantMessage));

            if ("tool_calls".equals(finishReason)) {
                JsonNode toolCalls = assistantMessage.path("tool_calls");
                for (JsonNode toolCall : toolCalls) {
                    String toolId = toolCall.path("id").asText();
                    String toolName = toolCall.path("function").path("name").asText();
                    String argsStr = toolCall.path("function").path("arguments").asText("{}");

                    log.info("Remediation iteration {}/{}: calling {} with args: {}",
                            i + 1, MAX_FIX_ITERATIONS, toolName, argsStr);

                    JsonNode args;
                    try {
                        args = objectMapper.readTree(argsStr);
                    } catch (Exception e) {
                        args = objectMapper.createObjectNode();
                    }

                    String toolResult = toolExecutor.executeTool(toolName, args);
                    messages.add(Map.of(
                        "role", "tool",
                        "tool_call_id", toolId,
                        "content", toolResult
                    ));
                }
            } else {
                return assistantMessage.path("content").asText("(no content)");
            }
        }

        return "(remediation agent exhausted iterations)";
    }

    private JsonNode callOpenAINoTools(List<Map<String, Object>> messages) {
        List<Map<String, Object>> finalMessages = new ArrayList<>(messages);
        finalMessages.add(Map.of("role", "user", "content",
            "You've gathered enough evidence. Now provide your final analysis with: root cause, affected code paths, cascading impact, and 2-3 actionable fixes."));
        return callOpenAI(finalMessages, false, null);
    }

    private JsonNode callOpenAIWithTools(List<Map<String, Object>> messages) {
        return callOpenAI(messages, true, toolExecutor.getToolDefinitions());
    }

    private JsonNode callOpenAI(List<Map<String, Object>> messages, boolean includeTools,
                                List<Map<String, Object>> tools) {
        String apiKey = properties.getOpenai().getApiKey();
        String model = properties.getOpenai().getModel();

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("messages", messages);
        if (includeTools && tools != null) {
            request.put("tools", tools);
        }
        request.put("max_tokens", 2000);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);

        try {
            ResponseEntity<String> response = restTemplate.exchange(
                "https://api.openai.com/v1/chat/completions",
                HttpMethod.POST,
                new HttpEntity<>(request, headers),
                String.class
            );
            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                return objectMapper.readTree(response.getBody());
            }
        } catch (Exception e) {
            log.warn("OpenAI call failed: {}", e.getMessage());
        }
        return null;
    }

    private Map<String, String> toLabelMap(JsonNode labelsNode) {
        Map<String, String> labels = new LinkedHashMap<>();
        if (labelsNode != null && labelsNode.isObject()) {
            labelsNode.fields().forEachRemaining(e -> labels.put(e.getKey(), e.getValue().asText()));
        }
        return labels;
    }

    private boolean shouldSkipAlert(Map<String, String> labels) {
        String alertName = labels.getOrDefault("alertname", "");
        if ("DatasourceNoData".equalsIgnoreCase(alertName)
                || "DatasourceError".equalsIgnoreCase(alertName)) {
            return true;
        }
        String service = labels.getOrDefault("service", "").toLowerCase(Locale.ROOT);
        if (service.isBlank() || IGNORED_SERVICES.contains(service)) {
            return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> jsonNodeToMap(JsonNode node) {
        try {
            return objectMapper.convertValue(node, Map.class);
        } catch (Exception e) {
            return Map.of("role", "assistant", "content", node.path("content").asText(""));
        }
    }
}
