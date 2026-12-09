package io.metricfolio.lab.collect;

import io.metricfolio.lab.LabProperties;
import io.metricfolio.lab.collect.ParsedLog.RateSample;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Group;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.support.Files2;
import io.metricfolio.lab.support.Json;
import io.metricfolio.lab.workspace.WorkspaceService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 실행 결과 수집: 작업 공간의 소스 스냅샷과 작업 공간 경로(cwd)가 일치하는 에이전트 로그를 복사하고 측정값을 계산한다.
 * 수집 자료는 실행 ID 아래 별도 디렉터리에 보존되어 실행 간 데이터가 섞이지 않는다.
 */
@Service
public class CollectionService {

    private final LabProperties properties;
    private final LabStore store;

    public CollectionService(LabProperties properties, LabStore store) {
        this.properties = properties;
        this.store = store;
    }

    public record Discovery(List<Path> codex, List<ClaudeLogParser.Source> claude) {

        public int total() {
            return codex.size() + claude.size();
        }
    }

    public Path runDir(long runId) {
        return properties.homePath().resolve("runs").resolve("run" + runId);
    }

    /** 작업 공간 경로와 cwd가 일치하는 세션 로그를 찾는다. */
    public Discovery discover(Run run) {
        String hostWorkspace = properties.toHostPath(Path.of(run.workspaceDir()));
        String target = Files2.normalizePath(hostWorkspace);
        List<Path> codex = new ArrayList<>();
        if (notBlank(properties.codexSessionsDir())) {
            Path root = Path.of(properties.codexSessionsDir());
            if (Files.isDirectory(root)) {
                try (Stream<Path> s = Files.walk(root)) {
                    s.filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                            .filter(p -> modifiedAfter(p, run.createdAt()))
                            .filter(p -> target.equals(Files2.normalizePath(CodexLogParser.sessionCwd(p))))
                            .sorted()
                            .forEach(codex::add);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        List<ClaudeLogParser.Source> claude = new ArrayList<>();
        if (notBlank(properties.claudeProjectsDir())) {
            // 컨테이너 안에서는 대소문자를 구분하므로 디렉터리 이름을 대소문자 무시로 대조한다.
            String encoded = ClaudeLogParser.encodeProjectDir(hostWorkspace);
            List<Path> dirs;
            Path root = Path.of(properties.claudeProjectsDir());
            try (Stream<Path> s = Files.isDirectory(root) ? Files.list(root) : Stream.empty()) {
                dirs = s.filter(Files::isDirectory).filter(d -> d.getFileName().toString().equalsIgnoreCase(encoded)).toList();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            for (Path dir : dirs) {
                try (Stream<Path> s = Files.walk(dir)) {
                    // Codex와 같이 실행 준비 이후 기록된 세션만 사용한다(같은 경로를 재사용한 이전 세션 제외).
                    s.filter(p -> p.getFileName().toString().endsWith(".jsonl")).filter(p -> modifiedAfter(p, run.createdAt())).sorted().forEach(p -> {
                        boolean sub = p.getParent().getFileName().toString().equals("subagents");
                        String cwd = ClaudeLogParser.firstCwd(p);
                        if (cwd == null || target.equals(Files2.normalizePath(cwd))) {
                            claude.add(new ClaudeLogParser.Source(p, sub));
                        }
                    });
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        return new Discovery(codex, claude);
    }

    /** 동시 제출(중복 클릭)로 같은 수집 폴더를 공유하지 않도록 직렬화한다. */
    public synchronized long collect(Run run, Group group) {
        Path workspace = Path.of(run.workspaceDir());
        if (!Files.isDirectory(workspace)) {
            throw new IllegalStateException("작업 공간이 없습니다: " + workspace);
        }
        int seq = store.collectionCount(run.id()) + 1;
        Path base = runDir(run.id()).resolve("collection-" + seq);
        while (Files.exists(base)) {
            // 이전 수집이 중간에 실패해 남긴 폴더는 재사용하지 않는다(삭제된 파일이 스냅샷에 남는 것을 방지).
            base = runDir(run.id()).resolve("collection-" + (++seq));
        }
        Path source = base.resolve("source");
        Files2.copyTree(workspace, source, Files2::notBuildOutput);

        Discovery found = discover(run);
        List<Map<String, Object>> sources = new ArrayList<>();
        List<Path> codexCopies = new ArrayList<>();
        for (Path f : found.codex()) {
            codexCopies.add(copyLog(f, base.resolve("logs/codex"), sources, "codex", "session"));
        }
        List<ClaudeLogParser.Source> claudeCopies = new ArrayList<>();
        for (ClaudeLogParser.Source s : found.claude()) {
            Path dest = base.resolve("logs/claude" + (s.subagent() ? "/subagents" : ""));
            claudeCopies.add(new ClaudeLogParser.Source(copyLog(s.file(), dest, sources, "claude-code", s.subagent() ? "subagent" : "session"), s.subagent()));
        }
        Path usageFile = workspace.resolve(WorkspaceService.MEASURE_DIR).resolve(WorkspaceService.CLAUDE_USAGE_FILE);
        List<RateSample> statusSamples = new ArrayList<>();
        if (Files.isRegularFile(usageFile)) {
            Path copy = copyLog(usageFile, base.resolve("logs/claude-statusline"), sources, "claude-code", "statusline");
            statusSamples.addAll(readStatusLine(copy));
        }

        boolean codexAgent = "codex".equals(group.agent());
        ParsedLog parsed;
        String usageNote;
        if (codexAgent) {
            parsed = new CodexLogParser().parse(codexCopies);
            usageNote = "Codex 세션 로그 token_count.rate_limits (정수 %, 첫 요청 응답 이후 관측)";
            statusSamples.clear();
            if (!claudeCopies.isEmpty()) {
                parsed.warnings.add("다른 에이전트(Claude Code) 기록이 같은 작업 공간에서 발견됨: 측정에서 제외");
            }
        } else {
            parsed = new ClaudeLogParser().parse(claudeCopies);
            usageNote = "Claude Code statusLine 입력 rate_limits 스냅샷 (대화형 CLI 구독 세션에서만 기록, 첫 응답 이후 관측)";
            if (!codexCopies.isEmpty()) {
                parsed.warnings.add("다른 에이전트(Codex) 기록이 같은 작업 공간에서 발견됨: 측정에서 제외");
            }
        }
        Map<String, Object> metrics = MetricsBuilder.build(parsed, statusSamples, usageNote);
        metrics.put("sessions", parsed.sessions.stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("file", s.file());
            m.put("sessionId", s.sessionId());
            m.put("kind", s.kind());
            m.put("firstAt", s.firstAt() == null ? null : s.firstAt().toString());
            m.put("lastAt", s.lastAt() == null ? null : s.lastAt().toString());
            return m;
        }).toList());
        metrics.put("workspaceHostPath", properties.toHostPath(workspace));
        metrics.put("collectedAt", Instant.now().toString());
        int logCount = codexAgent ? codexCopies.size() : claudeCopies.size();
        String status = logCount > 0 ? "COLLECTED" : "INCOMPLETE";
        if (logCount == 0) {
            parsed.warnings.add("작업 공간 경로와 일치하는 " + group.agentName() + " 로그를 찾지 못함");
        }
        long id = store.createCollection(run.id(), status, Json.write(metrics), Json.write(sources), source.toString());
        store.updateRunStatus(run.id(), "COLLECTED".equals(status) ? "COLLECTED" : "COLLECTION_INCOMPLETE");
        store.addEvent(run.id(), "COLLECTED", "수집 #" + seq + " " + status + ", 로그 " + logCount + "개");
        return id;
    }

    private Path copyLog(Path file, Path destDir, List<Map<String, Object>> sources, String provider, String kind) {
        try {
            Files.createDirectories(destDir);
            Path dest = destDir.resolve(file.getFileName().toString());
            Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("provider", provider);
            m.put("kind", kind);
            m.put("originalPath", file.toString());
            m.put("storedPath", runRelative(dest));
            m.put("sha256", Files2.sha256(dest));
            m.put("bytes", Files.size(dest));
            sources.add(m);
            return dest;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String runRelative(Path p) {
        return properties.homePath().resolve("runs").relativize(p).toString().replace('\\', '/');
    }

    static List<RateSample> readStatusLine(Path file) {
        List<RateSample> out = new ArrayList<>();
        for (String line : Files2.readString(file).split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            try {
                JsonNode j = Json.tree(line);
                JsonNode rl = j.path("rateLimits");
                Instant at = CodexLogParser.parseInstant(j.path("ts").asString(null));
                if (!rl.isObject() || at == null) {
                    continue;
                }
                JsonNode five = rl.path("five_hour");
                JsonNode week = rl.path("seven_day");
                out.add(new RateSample(at, five.path("used_percentage").isNumber() ? five.path("used_percentage").asDouble() : null,
                        five.path("resets_at").isNumber() ? five.path("resets_at").asLong() : null,
                        week.path("used_percentage").isNumber() ? week.path("used_percentage").asDouble() : null,
                        week.path("resets_at").isNumber() ? week.path("resets_at").asLong() : null, "claude statusLine"));
            } catch (RuntimeException e) {
                // 손상된 줄은 건너뛴다(원본은 보존됨).
            }
        }
        return out;
    }

    private static boolean modifiedAfter(Path p, Instant since) {
        try {
            return since == null || Files.getLastModifiedTime(p).toInstant().isAfter(since.minusSeconds(60));
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
