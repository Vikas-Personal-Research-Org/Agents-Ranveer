package com.ecom.observability.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Map;

/**
 * Opens a pull request on GitHub with the remediated file so a human can review and merge.
 */
@Service
public class GithubPrService {

    private static final Logger log = LoggerFactory.getLogger(GithubPrService.class);
    private static final DateTimeFormatter BRANCH_TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(ZoneOffset.UTC);

    @Value("${github.enabled:false}")
    private boolean enabled;

    @Value("${github.token:}")
    private String token;

    /** owner/repo */
    @Value("${github.repository:}")
    private String repository;

    @Value("${github.default-branch:main}")
    private String defaultBranch;

    @Value("${github.api-base-url:https://api.github.com}")
    private String apiBaseUrl;

    private final RestTemplate restTemplate;
    private final SourceCodeService sourceCode;
    private final ObjectMapper objectMapper;

    public GithubPrService(RestTemplate restTemplate, SourceCodeService sourceCode, ObjectMapper objectMapper) {
        this.restTemplate = restTemplate;
        this.sourceCode = sourceCode;
        this.objectMapper = objectMapper;
    }

    /**
     * Whether GitHub PR creation is turned on and minimally configured (token + owner/repo).
     */
    public boolean isPullRequestEnabled() {
        return enabled && token != null && !token.isBlank()
                && repository != null && !repository.isBlank() && repository.contains("/");
    }

    /**
     * @return empty if disabled; otherwise a short status line for the LLM tool response
     */
    public String openPullRequestIfConfigured(String service, String filePath, String originalCode, String patchedCode,
                                              String explanation, String rootCause, String patchFilename) {
        if (!enabled) {
            return "";
        }
        if (token == null || token.isBlank()) {
            log.warn("GitHub PR integration enabled but github.token is empty");
            return "GitHub PR skipped: token not configured";
        }
        if (repository == null || repository.isBlank() || repository.split("/").length != 2) {
            return "GitHub PR skipped: set github.repository to owner/repo";
        }

        String pathInRepo = sourceCode.repositoryRelativeJavaPath(service, filePath);
        if (pathInRepo == null) {
            return "GitHub PR skipped: unknown service '" + service + "'";
        }

        String[] ownerRepo = repository.trim().split("/", 2);
        String owner = ownerRepo[0];
        String repo = ownerRepo[1];
        BaseRef baseRef = resolveDefaultBranch(owner, repo);
        if (baseRef == null) {
            return "GitHub PR skipped: could not resolve default branch ref";
        }

        String safeService = service.replaceAll("[^a-zA-Z0-9_-]", "-");
        String safeFile = Path.of(filePath).getFileName().toString().replaceAll("[^a-zA-Z0-9_.-]", "-");
        String branch = "observability-agent/" + safeService + "-" + safeFile.replace(".java", "") + "-"
                + BRANCH_TS.format(Instant.now()) + "-" + Long.toUnsignedString(System.nanoTime(), 36);

        try {
            createBranch(owner, repo, branch, baseRef.sha());
        } catch (HttpStatusCodeException e) {
            log.warn("GitHub create branch failed: {} {}", e.getStatusCode(), e.getResponseBodyAsString());
            return "GitHub PR failed: could not create branch (" + e.getStatusCode() + ")";
        }

        FileOnBranch remoteFile;
        try {
            remoteFile = getFileContentAndSha(owner, repo, pathInRepo, branch);
        } catch (HttpStatusCodeException e) {
            log.warn("GitHub get file failed: {} {}", e.getStatusCode(), e.getResponseBodyAsString());
            return "GitHub PR failed: could not read file on branch (" + e.getStatusCode() + ")";
        } catch (Exception e) {
            log.warn("GitHub get file failed: {}", e.getMessage());
            return "GitHub PR failed: could not read file on branch";
        }

        if (!remoteFile.content().contains(originalCode)) {
            log.warn("GitHub PR: original_code not found in {} on branch {} — model snippet may not match default branch", pathInRepo, branch);
            return "GitHub PR skipped: original snippet not found in file on GitHub (rebase or adjust fix)";
        }

        int idx = remoteFile.content().indexOf(originalCode);
        String newContent = remoteFile.content().substring(0, idx) + patchedCode
                + remoteFile.content().substring(idx + originalCode.length());
        String fileSha = remoteFile.sha();

        String commitMessage = "[observability-agent] Auto-remediation: " + service + " — " + safeFile;
        try {
            commitFileUpdate(owner, repo, pathInRepo, branch, fileSha, newContent, commitMessage);
        } catch (HttpStatusCodeException e) {
            log.warn("GitHub commit failed: {} {}", e.getStatusCode(), e.getResponseBodyAsString());
            return "GitHub PR failed: could not commit file (" + e.getStatusCode() + ")";
        } catch (Exception e) {
            log.warn("GitHub commit failed: {}", e.getMessage());
            return "GitHub PR failed: could not commit file";
        }

        String title = "[observability-agent] Remediation: " + service + " — " + safeFile;
        String body = buildPrBody(service, pathInRepo, explanation, rootCause, patchFilename);
        String prUrl;
        try {
            prUrl = createPullRequest(owner, repo, branch, baseRef.branch(), title, body);
        } catch (HttpStatusCodeException e) {
            log.warn("GitHub create PR failed: {} {}", e.getStatusCode(), e.getResponseBodyAsString());
            return "GitHub PR failed: branch pushed but pull request could not be opened (" + e.getStatusCode() + ")";
        } catch (Exception e) {
            log.warn("GitHub create PR failed: {}", e.getMessage());
            return "GitHub PR failed: branch pushed but pull request could not be opened";
        }

        if (prUrl == null || prUrl.isBlank()) {
            return "GitHub PR failed: API returned no pull request URL (branch may still exist: " + branch + ")";
        }

        log.info("GitHub pull request opened: {}", prUrl);
        return "GitHub pull request opened: " + prUrl;
    }

    private String buildPrBody(String service, String pathInRepo, String explanation, String rootCause,
                               String patchFilename) {
        StringBuilder sb = new StringBuilder();
        sb.append("This PR was opened automatically by the **observability-agent** after alert remediation.\n\n");
        sb.append("**Service:** `").append(service).append("`\n\n");
        sb.append("**File:** `").append(pathInRepo).append("`\n\n");
        if (rootCause != null && !rootCause.isBlank()) {
            sb.append("**Root cause (model):**\n").append(rootCause).append("\n\n");
        }
        if (explanation != null && !explanation.isBlank()) {
            sb.append("**Explanation:**\n").append(explanation).append("\n\n");
        }
        sb.append("**Patch artifact:** `").append(patchFilename).append("`\n\n");
        sb.append("Please review the diff, run CI, and merge only if appropriate.");
        return sb.toString();
    }

    private HttpHeaders githubHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token.trim());
        h.set("Accept", "application/vnd.github+json");
        h.set("X-GitHub-Api-Version", "2022-11-28");
        return h;
    }

    private String api(String path) {
        String base = apiBaseUrl.endsWith("/") ? apiBaseUrl.substring(0, apiBaseUrl.length() - 1) : apiBaseUrl;
        return base + path;
    }

    private record BaseRef(String branch, String sha) {}

    private record FileOnBranch(String content, String sha) {}

    private BaseRef resolveDefaultBranch(String owner, String repo) {
        java.util.LinkedHashSet<String> candidates = new java.util.LinkedHashSet<>();
        candidates.add(defaultBranch);
        candidates.add("main");
        candidates.add("master");
        for (String branch : candidates) {
            try {
                ResponseEntity<String> res = restTemplate.exchange(
                        api("/repos/" + owner + "/" + repo + "/git/ref/heads/" + branch),
                        HttpMethod.GET,
                        new HttpEntity<>(githubHeaders()),
                        String.class);
                JsonNode node = objectMapper.readTree(res.getBody());
                if (node.has("object") && node.get("object").has("sha")) {
                    return new BaseRef(branch, node.get("object").get("sha").asText());
                }
            } catch (HttpStatusCodeException ignored) {
                // try next branch name
            } catch (Exception e) {
                log.debug("resolveDefaultBranch: {}", e.getMessage());
            }
        }
        return null;
    }

    private void createBranch(String owner, String repo, String branch, String sha) {
        String body;
        try {
            body = objectMapper.writeValueAsString(Map.of("ref", "refs/heads/" + branch, "sha", sha));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        HttpHeaders h = githubHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        restTemplate.exchange(
                api("/repos/" + owner + "/" + repo + "/git/refs"),
                HttpMethod.POST,
                new HttpEntity<>(body, h),
                String.class);
    }

    private FileOnBranch getFileContentAndSha(String owner, String repo, String path, String ref) throws Exception {
        String encodedPath = java.net.URLEncoder.encode(path, StandardCharsets.UTF_8).replace("+", "%20");
        ResponseEntity<String> res = restTemplate.exchange(
                api("/repos/" + owner + "/" + repo + "/contents/" + encodedPath + "?ref=" + java.net.URLEncoder.encode(ref, StandardCharsets.UTF_8)),
                HttpMethod.GET,
                new HttpEntity<>(githubHeaders()),
                String.class);
        JsonNode node = objectMapper.readTree(res.getBody());
        if (node.has("type") && "dir".equals(node.get("type").asText())) {
            throw new IllegalStateException("path is a directory, not a file");
        }
        if (!node.has("sha") || !node.has("content")) {
            throw new IllegalStateException("GitHub contents response missing sha or content");
        }
        String sha = node.get("sha").asText();
        String b64 = node.get("content").asText().replaceAll("\\s", "");
        byte[] raw = Base64.getDecoder().decode(b64);
        String text = new String(raw, StandardCharsets.UTF_8);
        return new FileOnBranch(text, sha);
    }

    private void commitFileUpdate(String owner, String repo, String path, String branch, String fileSha,
                                  String newContent, String message) {
        String b64 = Base64.getEncoder().encodeToString(newContent.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> payload = Map.of(
                "message", message,
                "content", b64,
                "branch", branch,
                "sha", fileSha
        );
        String body;
        try {
            body = objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        HttpHeaders h = githubHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        String encodedPath = java.net.URLEncoder.encode(path, StandardCharsets.UTF_8).replace("+", "%20");
        restTemplate.exchange(
                api("/repos/" + owner + "/" + repo + "/contents/" + encodedPath),
                HttpMethod.PUT,
                new HttpEntity<>(body, h),
                String.class);
    }

    private String createPullRequest(String owner, String repo, String headBranch, String baseBranch, String title,
                                     String body) throws Exception {
        Map<String, String> payload = Map.of(
                "title", title,
                "head", headBranch,
                "base", baseBranch,
                "body", body
        );
        String json = objectMapper.writeValueAsString(payload);
        HttpHeaders h = githubHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> res = restTemplate.exchange(
                api("/repos/" + owner + "/" + repo + "/pulls"),
                HttpMethod.POST,
                new HttpEntity<>(json, h),
                String.class);
        JsonNode node = objectMapper.readTree(res.getBody());
        return node.path("html_url").asText("");
    }
}
