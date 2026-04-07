package com.ecom.observability.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Loads Codebase-Graph.json at startup and provides query methods
 * for the LLM agent to understand the code structure.
 */
@Service
public class CodebaseGraphService {

    private static final Logger log = LoggerFactory.getLogger(CodebaseGraphService.class);

    @Value("${codebase.graph.path:/data/Codebase-Graph.json}")
    private String graphPath;

    private final ObjectMapper objectMapper;

    private final Map<Integer, GraphNode> nodesById = new HashMap<>();
    private final Map<String, List<GraphNode>> nodesByLabel = new HashMap<>();
    private final Map<String, List<GraphNode>> nodesByName = new HashMap<>();
    private final List<GraphRelationship> relationships = new ArrayList<>();
    private final Map<Integer, List<GraphRelationship>> outgoing = new HashMap<>();
    private final Map<Integer, List<GraphRelationship>> incoming = new HashMap<>();

    private boolean loaded = false;

    public CodebaseGraphService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    public void init() {
        File file = new File(graphPath);
        if (!file.exists()) {
            log.warn("Codebase graph not found at {}. Codebase tools will be unavailable.", graphPath);
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(file);
            loadNodes(root.path("nodes"));
            loadRelationships(root.path("relationships"));
            loaded = true;
            log.info("Codebase graph loaded: {} nodes, {} relationships", nodesById.size(), relationships.size());
        } catch (Exception e) {
            log.warn("Failed to load codebase graph: {}", e.getMessage());
        }
    }

    public boolean isLoaded() {
        return loaded;
    }

    private void loadNodes(JsonNode nodesArray) {
        for (JsonNode n : nodesArray) {
            int id = n.path("node_id").asInt();
            List<String> labels = new ArrayList<>();
            n.path("labels").forEach(l -> labels.add(l.asText()));
            Map<String, String> props = new LinkedHashMap<>();
            n.path("properties").fields().forEachRemaining(e -> props.put(e.getKey(), e.getValue().asText("")));

            GraphNode node = new GraphNode(id, labels, props);
            nodesById.put(id, node);

            for (String label : labels) {
                nodesByLabel.computeIfAbsent(label, k -> new ArrayList<>()).add(node);
            }
            String name = props.getOrDefault("name", "").toLowerCase();
            if (!name.isEmpty()) {
                nodesByName.computeIfAbsent(name, k -> new ArrayList<>()).add(node);
            }
        }
    }

    private void loadRelationships(JsonNode relsArray) {
        for (JsonNode r : relsArray) {
            GraphRelationship rel = new GraphRelationship(
                r.path("from_id").asInt(),
                r.path("to_id").asInt(),
                r.path("type").asText()
            );
            relationships.add(rel);
            outgoing.computeIfAbsent(rel.fromId(), k -> new ArrayList<>()).add(rel);
            incoming.computeIfAbsent(rel.toId(), k -> new ArrayList<>()).add(rel);
        }
    }

    /**
     * Get the structure of a service: its classes, interfaces, and their methods.
     */
    public String getServiceStructure(String serviceName) {
        if (!loaded) return "(codebase graph not loaded)";

        String normalized = serviceName.toLowerCase().replace("-", "").replace("_", "");
        GraphNode project = nodesByLabel.getOrDefault("Project", List.of()).stream()
            .filter(n -> {
                String pn = n.prop("name").toLowerCase().replace("-", "").replace("_", "");
                return pn.contains(normalized) || normalized.contains(pn);
            })
            .findFirst().orElse(null);

        if (project == null) return "Service '" + serviceName + "' not found. Available: " + getProjectNames();

        Set<Integer> allIds = collectDescendants(project.id());
        List<GraphNode> classes = allIds.stream()
            .map(nodesById::get)
            .filter(Objects::nonNull)
            .filter(n -> n.hasLabel("Class") || n.hasLabel("Interface") || n.hasLabel("Enum"))
            .sorted(Comparator.comparing(n -> n.prop("name")))
            .toList();

        StringBuilder sb = new StringBuilder();
        sb.append("Service: ").append(project.prop("name")).append("\n");
        sb.append("Classes/Interfaces: ").append(classes.size()).append("\n\n");

        for (GraphNode cls : classes) {
            sb.append(cls.labelsStr()).append(": ").append(cls.prop("name"));
            String qn = cls.prop("qualified_name");
            if (!qn.isEmpty()) sb.append(" (").append(qn).append(")");
            sb.append("\n");

            List<GraphNode> methods = outgoing.getOrDefault(cls.id(), List.of()).stream()
                .filter(r -> "DEFINES_METHOD".equals(r.type()))
                .map(r -> nodesById.get(r.toId()))
                .filter(Objects::nonNull)
                .toList();

            for (GraphNode m : methods) {
                sb.append("  - ").append(m.prop("name"));
                String sig = m.prop("signature");
                if (!sig.isEmpty()) sb.append(" :: ").append(sig);
                sb.append("\n");
            }

            List<String> calls = outgoing.getOrDefault(cls.id(), List.of()).stream()
                .filter(r -> "CALLS".equals(r.type()))
                .map(r -> nodesById.get(r.toId()))
                .filter(Objects::nonNull)
                .map(n -> n.prop("qualified_name").isEmpty() ? n.prop("name") : n.prop("qualified_name"))
                .toList();
            if (!calls.isEmpty()) {
                sb.append("  → calls: ").append(String.join(", ", calls)).append("\n");
            }
            sb.append("\n");
        }

        return truncate(sb.toString(), 5000);
    }

    /**
     * Get details of a specific class: methods, what it calls, who calls it.
     */
    public String getClassDetails(String className) {
        if (!loaded) return "(codebase graph not loaded)";

        String lc = className.toLowerCase();
        GraphNode cls = nodesByLabel.getOrDefault("Class", List.of()).stream()
            .filter(n -> n.prop("name").toLowerCase().equals(lc)
                || n.prop("qualified_name").toLowerCase().contains(lc))
            .findFirst()
            .orElse(null);

        if (cls == null) {
            cls = nodesByLabel.getOrDefault("Interface", List.of()).stream()
                .filter(n -> n.prop("name").toLowerCase().equals(lc))
                .findFirst().orElse(null);
        }
        if (cls == null) return "Class '" + className + "' not found in the codebase graph.";

        StringBuilder sb = new StringBuilder();
        sb.append(cls.labelsStr()).append(": ").append(cls.prop("name")).append("\n");
        sb.append("Qualified: ").append(cls.prop("qualified_name")).append("\n\n");

        List<GraphNode> methods = outgoing.getOrDefault(cls.id(), List.of()).stream()
            .filter(r -> "DEFINES_METHOD".equals(r.type()))
            .map(r -> nodesById.get(r.toId()))
            .filter(Objects::nonNull)
            .toList();
        sb.append("Methods (").append(methods.size()).append("):\n");
        for (GraphNode m : methods) {
            sb.append("  - ").append(m.prop("name"));
            String sig = m.prop("signature");
            if (!sig.isEmpty()) sb.append(" :: ").append(sig);
            sb.append("\n");

            List<String> mCalls = outgoing.getOrDefault(m.id(), List.of()).stream()
                .filter(r -> "CALLS".equals(r.type()))
                .map(r -> nodesById.get(r.toId()))
                .filter(Objects::nonNull)
                .map(n -> n.prop("name"))
                .toList();
            if (!mCalls.isEmpty()) {
                sb.append("    → calls: ").append(String.join(", ", mCalls)).append("\n");
            }
        }

        List<String> calledBy = incoming.getOrDefault(cls.id(), List.of()).stream()
            .filter(r -> "CALLS".equals(r.type()))
            .map(r -> nodesById.get(r.fromId()))
            .filter(Objects::nonNull)
            .map(n -> n.prop("qualified_name").isEmpty() ? n.prop("name") : n.prop("qualified_name"))
            .toList();
        if (!calledBy.isEmpty()) {
            sb.append("\nCalled by:\n");
            calledBy.forEach(c -> sb.append("  ← ").append(c).append("\n"));
        }

        List<String> imports = outgoing.getOrDefault(cls.id(), List.of()).stream()
            .filter(r -> "IMPORTS".equals(r.type()))
            .map(r -> nodesById.get(r.toId()))
            .filter(Objects::nonNull)
            .map(n -> n.prop("name"))
            .toList();
        if (!imports.isEmpty()) {
            sb.append("\nImports: ").append(String.join(", ", imports)).append("\n");
        }

        return truncate(sb.toString(), 4000);
    }

    /**
     * Trace call chain outward from a method or class (BFS, max depth 3).
     */
    public String traceCallChain(String startName) {
        if (!loaded) return "(codebase graph not loaded)";

        String lc = startName.toLowerCase();
        GraphNode start = nodesById.values().stream()
            .filter(n -> (n.hasLabel("Method") || n.hasLabel("Class"))
                && (n.prop("name").toLowerCase().equals(lc)
                    || n.prop("qualified_name").toLowerCase().contains(lc)))
            .findFirst().orElse(null);

        if (start == null) return "'" + startName + "' not found.";

        StringBuilder sb = new StringBuilder();
        sb.append("Call chain from: ").append(start.prop("name")).append(" (").append(start.labelsStr()).append(")\n\n");

        Set<Integer> visited = new HashSet<>();
        Queue<int[]> queue = new LinkedList<>();
        queue.add(new int[]{start.id(), 0});
        visited.add(start.id());

        while (!queue.isEmpty()) {
            int[] current = queue.poll();
            int nodeId = current[0];
            int depth = current[1];
            if (depth > 3) continue;

            GraphNode node = nodesById.get(nodeId);
            if (node == null) continue;

            String indent = "  ".repeat(depth);
            sb.append(indent).append(node.prop("name"));
            if (!node.prop("qualified_name").isEmpty()) {
                sb.append(" [").append(node.labelsStr()).append("]");
            }
            sb.append("\n");

            if (depth < 3) {
                for (GraphRelationship r : outgoing.getOrDefault(nodeId, List.of())) {
                    if ("CALLS".equals(r.type()) && !visited.contains(r.toId())) {
                        visited.add(r.toId());
                        queue.add(new int[]{r.toId(), depth + 1});
                    }
                }
            }
        }

        return truncate(sb.toString(), 4000);
    }

    public String getProjectNames() {
        return nodesByLabel.getOrDefault("Project", List.of()).stream()
            .map(n -> n.prop("name"))
            .collect(Collectors.joining(", "));
    }

    private Set<Integer> collectDescendants(int rootId) {
        Set<Integer> result = new HashSet<>();
        Queue<Integer> queue = new LinkedList<>();
        queue.add(rootId);
        result.add(rootId);
        while (!queue.isEmpty()) {
            int id = queue.poll();
            for (GraphRelationship r : outgoing.getOrDefault(id, List.of())) {
                if (r.type().startsWith("CONTAINS_") || "DEFINES".equals(r.type()) || "DEFINES_METHOD".equals(r.type())) {
                    if (result.add(r.toId())) {
                        queue.add(r.toId());
                    }
                }
            }
        }
        return result;
    }

    private String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "\n...(truncated)";
    }

    public record GraphNode(int id, List<String> labels, Map<String, String> properties) {
        String prop(String key) { return properties.getOrDefault(key, ""); }
        boolean hasLabel(String label) { return labels.contains(label); }
        String labelsStr() { return String.join("/", labels); }
    }

    public record GraphRelationship(int fromId, int toId, String type) {}
}
