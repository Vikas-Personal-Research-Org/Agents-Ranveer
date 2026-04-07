package com.ecom.observability.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

@Service
public class SourceCodeService {

    private static final Logger log = LoggerFactory.getLogger(SourceCodeService.class);

    private static final Map<String, String> SERVICE_TO_PACKAGE = Map.ofEntries(
        Map.entry("order-service", "ecom-order-service"),
        Map.entry("payment-service", "ecom-payment-service"),
        Map.entry("inventory-service", "ecom-inventory-service"),
        Map.entry("notification-service", "ecom-notification-service"),
        Map.entry("product-service", "ecom-product-service"),
        Map.entry("user-service", "ecom-user-service"),
        Map.entry("api-gateway", "ecom-api-gateway"),
        Map.entry("config-server", "ecom-config-server"),
        Map.entry("discovery-server", "ecom-discovery-server")
    );

    @Value("${source.code.base-path:/sources}")
    private String basePath;

    private boolean available = false;

    @PostConstruct
    public void init() {
        Path base = Path.of(basePath);
        if (Files.isDirectory(base)) {
            available = true;
            log.info("Source code mounted at {} — code fix tools enabled", basePath);
        } else {
            log.warn("Source code not found at {} — code fix tools disabled", basePath);
        }
    }

    public boolean isAvailable() {
        return available;
    }

    public String readSourceFile(String service, String filePath) {
        Path resolved = resolveAndValidate(service, filePath);
        if (resolved == null) {
            return "Error: invalid service or file path";
        }
        if (!Files.exists(resolved)) {
            return "Error: file not found — " + filePath;
        }
        try {
            String content = Files.readString(resolved);
            if (content.length() > 8000) {
                return content.substring(0, 8000) + "\n...(truncated at 8000 chars)";
            }
            return content;
        } catch (IOException e) {
            return "Error reading file: " + e.getMessage();
        }
    }

    /**
     * Full file contents for applying patches (no truncation). Returns null if unavailable.
     */
    public String readFullSourceFile(String service, String filePath) {
        Path resolved = resolveAndValidate(service, filePath);
        if (resolved == null || !Files.exists(resolved)) {
            return null;
        }
        try {
            return Files.readString(resolved);
        } catch (IOException e) {
            log.debug("readFullSourceFile failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Absolute path to the Maven module root for a service (e.g. {@code .../ecom-order-service}), or null.
     */
    public Path projectRootPath(String service) {
        String projectDir = SERVICE_TO_PACKAGE.get(normalizeService(service));
        if (projectDir == null) {
            return null;
        }
        Path root = Path.of(basePath, projectDir);
        return Files.isDirectory(root) ? root : null;
    }

    /**
     * Resolved absolute path to a Java file under {@code src/main/java}, or null if invalid.
     */
    public Path resolveValidatedSourcePath(String service, String filePath) {
        return resolveAndValidate(service, filePath);
    }

    /**
     * Path relative to repository root for GitHub API (e.g. {@code ecom-order-service/src/main/java/com/ecom/...}).
     */
    public String repositoryRelativeJavaPath(String service, String filePath) {
        String projectDir = SERVICE_TO_PACKAGE.get(normalizeService(service));
        if (projectDir == null) {
            return null;
        }
        String normalized = filePath.replace('\\', '/');
        return projectDir + "/src/main/java/" + normalized;
    }

    public String listSourceFiles(String service, String directory) {
        String projectDir = SERVICE_TO_PACKAGE.get(normalizeService(service));
        if (projectDir == null) {
            return "Error: unknown service '" + service + "'. Known: " + SERVICE_TO_PACKAGE.keySet();
        }

        Path srcRoot = Path.of(basePath, projectDir, "src/main/java");
        Path target = (directory == null || directory.isBlank())
                ? srcRoot
                : srcRoot.resolve(directory).normalize();

        if (!target.startsWith(srcRoot) || !Files.isDirectory(target)) {
            return "Error: directory not found — " + directory;
        }

        List<String> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(target, 10)) {
            stream.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                  .forEach(p -> entries.add(srcRoot.relativize(p).toString()));
        } catch (IOException e) {
            return "Error listing files: " + e.getMessage();
        }

        if (entries.isEmpty()) return "(no .java files found)";
        return String.join("\n", entries);
    }

    private Path resolveAndValidate(String service, String filePath) {
        String projectDir = SERVICE_TO_PACKAGE.get(normalizeService(service));
        if (projectDir == null) return null;

        Path srcRoot = Path.of(basePath, projectDir, "src/main/java");
        Path resolved = srcRoot.resolve(filePath).normalize();

        if (!resolved.startsWith(srcRoot)) return null;
        if (!resolved.toString().endsWith(".java")) return null;

        return resolved;
    }

    private String normalizeService(String service) {
        if (service == null) return "";
        String s = service.toLowerCase().trim();
        s = s.replace("ecom-", "");
        return s;
    }
}
