package com.ecom.observability.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class CodeFixService {

    private static final Logger log = LoggerFactory.getLogger(CodeFixService.class);
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(ZoneOffset.UTC);

    @Value("${codefix.output.path:/patches}")
    private String outputPath;

    private final ObjectMapper objectMapper;
    private final PatchBuildValidationService patchValidation;
    private final GithubPrService githubPrService;
    private boolean available = false;

    public CodeFixService(ObjectMapper objectMapper, PatchBuildValidationService patchValidation,
                          GithubPrService githubPrService) {
        this.objectMapper = objectMapper.copy().enable(SerializationFeature.INDENT_OUTPUT);
        this.patchValidation = patchValidation;
        this.githubPrService = githubPrService;
    }

    @PostConstruct
    public void init() {
        try {
            Path dir = Path.of(outputPath);
            Files.createDirectories(dir);
            available = true;
            log.info("Code fix output directory ready at {}", outputPath);
        } catch (IOException e) {
            log.warn("Cannot create code fix output directory at {}: {}", outputPath, e.getMessage());
        }
    }

    public boolean isAvailable() {
        return available;
    }

    /**
     * Persist a proposed code fix as a JSON patch file.
     *
     * @return the filename written, or an error message
     */
    public String writePatch(String service, String filePath, String originalCode,
                             String patchedCode, String explanation, String rootCause) {
        if (!available) {
            return "Error: patch output directory not available";
        }

        String timestamp = TS_FMT.format(Instant.now());
        String safeService = service.replaceAll("[^a-zA-Z0-9_-]", "_");
        String safeFile = Path.of(filePath).getFileName().toString().replace(".java", "");
        String filename = String.format("patch_%s_%s_%s.json", safeService, safeFile, timestamp);

        PatchBuildValidationService.PatchValidationOutcome validation =
                patchValidation.validatePatch(service, filePath, originalCode, patchedCode);

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("generated_at", Instant.now().toString());
        patch.put("service", service);
        patch.put("file_path", filePath);
        patch.put("root_cause", rootCause);
        patch.put("explanation", explanation);
        patch.put("original_code", originalCode);
        patch.put("patched_code", patchedCode);
        patch.put("validation", validation.toPatchJsonMap());

        try {
            Path outFile = Path.of(outputPath, filename);
            objectMapper.writeValue(outFile.toFile(), patch);
            log.info("Code fix patch written: {}", outFile);
            String result = "Patch saved: " + filename + ". " + validation.summary();
            if (validation.ran() && !validation.logTail().isBlank()) {
                log.debug("Compile validation log tail:\n{}", validation.logTail());
            }

            if (githubPrService.isPullRequestEnabled() && validation.shouldBlockPullRequest()) {
                result = result + " GitHub PR skipped: compile validation failed — fix the patch or review log_tail in JSON.";
                return result;
            }

            String prStatus = githubPrService.openPullRequestIfConfigured(
                    service, filePath, originalCode, patchedCode, explanation, rootCause, filename);
            if (prStatus != null && !prStatus.isBlank()) {
                result = result + ". " + prStatus;
            }
            return result;
        } catch (IOException e) {
            log.warn("Failed to write patch {}: {}", filename, e.getMessage());
            return "Error writing patch: " + e.getMessage();
        }
    }
}
