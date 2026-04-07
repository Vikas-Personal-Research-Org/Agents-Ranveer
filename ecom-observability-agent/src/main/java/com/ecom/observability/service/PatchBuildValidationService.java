package com.ecom.observability.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Copies the affected Maven module to a temp directory, applies the patch, and runs {@code mvn compile}
 * so remediations are checked before opening a GitHub PR.
 */
@Service
public class PatchBuildValidationService {

    private static final Logger log = LoggerFactory.getLogger(PatchBuildValidationService.class);
    private static final int LOG_TAIL_MAX = 6000;

    @Value("${patch.validation.enabled:true}")
    private boolean enabled;

    /** If true and {@code mvn} is not on PATH, validation is skipped (PR may still open). */
    @Value("${patch.validation.lenient-if-maven-missing:true}")
    private boolean lenientIfMavenMissing;

    @Value("${patch.validation.timeout-seconds:600}")
    private int timeoutSeconds;

    @Value("${patch.validation.maven-local-repo:}")
    private String mavenLocalRepo;

    private final SourceCodeService sourceCode;

    public PatchBuildValidationService(SourceCodeService sourceCode) {
        this.sourceCode = sourceCode;
    }

    /**
     * @param originalCode snippet to replace (must appear in mounted file)
     * @param patchedCode  replacement
     */
    public PatchValidationOutcome validatePatch(String service, String filePath, String originalCode, String patchedCode) {
        if (!enabled) {
            return PatchValidationOutcome.skipped("Patch compile validation disabled");
        }
        if (!sourceCode.isAvailable()) {
            return PatchValidationOutcome.skipped("Source mount not available");
        }

        Path projectRoot = sourceCode.projectRootPath(service);
        if (projectRoot == null || !Files.isDirectory(projectRoot)) {
            return PatchValidationOutcome.skipped("Unknown service or project directory missing");
        }

        String current = sourceCode.readFullSourceFile(service, filePath);
        if (current == null) {
            return PatchValidationOutcome.failed("Could not read source file from mount", "");
        }
        if (!current.contains(originalCode)) {
            return PatchValidationOutcome.failed("original_code not found in mounted file (cannot simulate build)", "");
        }

        Path resolved = sourceCode.resolveValidatedSourcePath(service, filePath);
        if (resolved == null) {
            return PatchValidationOutcome.failed("Invalid file path", "");
        }

        Path tempRoot = null;
        try {
            tempRoot = Files.createTempDirectory("patch-validation-");
            copyModuleSources(projectRoot, tempRoot);

            Path tempFile = tempRoot.resolve(projectRoot.relativize(resolved));
            Files.createDirectories(tempFile.getParent());
            int idx = current.indexOf(originalCode);
            String newContent = current.substring(0, idx) + patchedCode + current.substring(idx + originalCode.length());
            Files.writeString(tempFile, newContent, StandardCharsets.UTF_8);

            String mvn = resolveMavenCommand();
            List<String> cmd = new ArrayList<>();
            cmd.add(mvn);
            cmd.add("-q");
            cmd.add("-DskipTests");
            cmd.add("compile");
            if (mavenLocalRepo != null && !mavenLocalRepo.isBlank()) {
                cmd.add("-Dmaven.repo.local=" + mavenLocalRepo);
            }

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(tempRoot.toFile());
            pb.redirectErrorStream(true);
            if (mavenLocalRepo != null && !mavenLocalRepo.isBlank()) {
                Path parent = Path.of(mavenLocalRepo).getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
            }

            Process p;
            try {
                p = pb.start();
            } catch (IOException e) {
                String msg = "Could not start Maven (" + e.getMessage() + ")";
                if (lenientIfMavenMissing) {
                    log.warn(msg);
                    return PatchValidationOutcome.skipped(msg);
                }
                return PatchValidationOutcome.failed(msg, "");
            }
            StringBuilder output = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    output.append(line).append('\n');
                    if (output.length() > 200_000) {
                        break;
                    }
                }
            }

            boolean finished = p.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return PatchValidationOutcome.failed("mvn compile timed out after " + timeoutSeconds + "s",
                        tail(output.toString()));
            }

            int exit = p.exitValue();
            String tail = tail(output.toString());
            if (exit == 0) {
                log.info("Patch compile validation succeeded for {} / {}", service, filePath);
                return PatchValidationOutcome.ok(tail);
            }
            log.warn("Patch compile validation failed (exit {}) for {} / {}", exit, service, filePath);
            return PatchValidationOutcome.failed("mvn compile failed (exit " + exit + ")", tail);
        } catch (Exception e) {
            log.warn("Patch compile validation error: {}", e.getMessage());
            return PatchValidationOutcome.failed("Validation error: " + e.getMessage(), "");
        } finally {
            if (tempRoot != null) {
                deleteRecursiveQuietly(tempRoot);
            }
        }
    }

    private static String resolveMavenCommand() {
        String home = System.getenv("MAVEN_HOME");
        if (home != null && !home.isBlank()) {
            Path mvn = Path.of(home, "bin", "mvn");
            if (Files.isExecutable(mvn)) {
                return mvn.toString();
            }
        }
        return "mvn";
    }

    private static void copyModuleSources(Path projectRoot, Path dst) throws IOException {
        Path pom = projectRoot.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            throw new IOException("pom.xml not found under " + projectRoot);
        }
        Files.createDirectories(dst);
        Files.copy(pom, dst.resolve("pom.xml"), StandardCopyOption.REPLACE_EXISTING);

        Path src = projectRoot.resolve("src");
        if (Files.isDirectory(src)) {
            Path dstSrc = dst.resolve("src");
            Files.createDirectories(dstSrc);
            copyRecursive(src, dstSrc);
        }

        Path mvnw = projectRoot.resolve("mvnw");
        if (Files.isRegularFile(mvnw)) {
            Files.copy(mvnw, dst.resolve("mvnw"), StandardCopyOption.REPLACE_EXISTING);
        }
        Path mvnwCmd = projectRoot.resolve("mvnw.cmd");
        if (Files.isRegularFile(mvnwCmd)) {
            Files.copy(mvnwCmd, dst.resolve("mvnw.cmd"), StandardCopyOption.REPLACE_EXISTING);
        }
        Path dotMvn = projectRoot.resolve(".mvn");
        if (Files.isDirectory(dotMvn)) {
            copyRecursive(dotMvn, dst.resolve(".mvn"));
        }
    }

    private static void copyRecursive(Path src, Path dst) throws IOException {
        try (Stream<Path> walk = Files.walk(src)) {
            List<Path> paths = walk.toList();
            for (Path p : paths) {
                Path rel = src.relativize(p);
                Path target = dst.resolve(rel);
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteRecursiveQuietly(Path root) {
        try {
            if (root == null || !Files.exists(root)) {
                return;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            }
        } catch (IOException ignored) {
        }
    }

    private static String tail(String s) {
        if (s == null || s.length() <= LOG_TAIL_MAX) {
            return s == null ? "" : s;
        }
        return "... (truncated)\n" + s.substring(s.length() - LOG_TAIL_MAX);
    }

    /**
     * Outcome of a compile check on the patched module copy.
     */
    public record PatchValidationOutcome(
            boolean ran,
            boolean success,
            String summary,
            String logTail
    ) {
        static PatchValidationOutcome skipped(String reason) {
            return new PatchValidationOutcome(false, true, reason, "");
        }

        static PatchValidationOutcome ok(String logTail) {
            return new PatchValidationOutcome(true, true, "Patch compile validation passed (mvn compile).", logTail);
        }

        static PatchValidationOutcome failed(String summary, String logTail) {
            return new PatchValidationOutcome(true, false, summary, logTail == null ? "" : logTail);
        }

        /** If validation ran and compile failed, block opening a GitHub PR. */
        public boolean shouldBlockPullRequest() {
            return ran && !success;
        }

        public Map<String, Object> toPatchJsonMap() {
            String status = !ran ? "skipped" : (success ? "passed" : "failed");
            return Map.of(
                    "status", status,
                    "ran", ran,
                    "success", success,
                    "summary", summary,
                    "log_tail", logTail
            );
        }
    }
}
