package io.metricfolio.lab.collect;

import io.metricfolio.lab.LabProperties;
import io.metricfolio.lab.collect.ParsedLog.RateSample;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.AgentSession;
import io.metricfolio.lab.store.Records.Group;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.support.Files2;
import io.metricfolio.lab.support.Json;
import io.metricfolio.lab.workspace.WorkspaceService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * 실행 결과 수집: 작업 공간의 소스 스냅샷과 실행에 연결된 에이전트 로그를 복사하고 측정값을 계산한다.
 * 수집 자료는 실행 ID 아래 별도 디렉터리에 보존되어 실행 간 데이터가 섞이지 않는다.
 */
@Service
public class CollectionService {

    private static final String SESSION_ALREADY_LINKED = "이 메인 세션은 이미 다른 실행에 연결되어 있습니다.";
    private static final String OTHER_RUN_WORKSPACE = "다른 실행의 결과물 작업 공간에서 시작한 세션은 연결할 수 없습니다.";
    private static final String CODEX_USAGE = "Codex 세션 로그 token_count.rate_limits";
    private static final String CLAUDE_USAGE = "Claude Code statusLine 입력 rate_limits 스냅샷 (대화형 CLI 구독 세션)";

    private final LabProperties properties;
    private final LabStore store;

    public CollectionService(LabProperties properties, LabStore store) {
        this.properties = properties;
        this.store = store;
    }

    public record Discovery(List<Path> codex, List<ClaudeLogParser.Source> claude, List<String> warnings) {

        public int total() {
            return codex.size() + claude.size();
        }
    }

    public record LinkedDiscovery(DelegatedSessions.Link link, Discovery logs) {
    }

    public record RunDiscovery(Discovery main, List<LinkedDiscovery> delegated, List<String> warnings, boolean complete) {

        public int total() {
            return main.total() + delegated.stream().mapToInt(item -> item.logs().total()).sum();
        }
    }

    private record Resolved(AgentSession session, RunDiscovery discovery, Instant cutoff, String identification) {
    }

    private record LogCopies(List<Path> codex, List<ClaudeLogParser.Source> claude) {
    }

    public Path runDir(long runId) {
        return properties.homePath().resolve("runs").resolve("run" + runId);
    }

    public synchronized void configureAgentSession(long runId, String cwd, String sessionId) {
        Run run = store.run(runId).orElseThrow();
        cwd = cwd.strip();
        sessionId = sessionId.strip().toLowerCase(Locale.ROOT);
        if (cwd.isEmpty() && sessionId.isEmpty()) {
            store.clearAgentSession(runId);
            return;
        }
        String workspace = properties.toHostPath(Path.of(run.workspaceDir()));
        if (cwd.isEmpty()) {
            // 작업 공간 직접 실행의 예외 복구: 실행 디렉터리는 결과물 작업 공간이고 메인 세션 ID만 직접 연결한다.
            cwd = workspace;
        }
        if (!DelegatedSessions.validCwd(cwd)) {
            throw new IllegalArgumentException("에이전트를 실행할 호스트 디렉터리의 절대 경로를 입력하세요.");
        }
        if (ExternalAgentLogs.hostPath(cwd).equals(ExternalAgentLogs.hostPath(workspace)) && sessionId.isEmpty()) {
            throw new IllegalArgumentException("결과물 작업 공간에서 직접 실행할 때는 메인 세션 ID만 입력하거나 설정을 비워 두세요.");
        }
        if (isOtherWorkspace(cwd, otherWorkspaces(run))) {
            throw new IllegalArgumentException(OTHER_RUN_WORKSPACE);
        }
        if (!sessionId.isEmpty() && !DelegatedSessions.validId(sessionId)) {
            throw new IllegalArgumentException("메인 세션 ID를 UUID 형식으로 입력하세요.");
        }
        String agent = store.group(run.groupId()).agent();
        if (!sessionId.isEmpty() && store.agentSessionOwnedByAnotherRun(runId, agent, sessionId)) {
            throw new IllegalArgumentException(SESSION_ALREADY_LINKED);
        }
        try {
            store.saveAgentSession(runId, agent, new AgentSession(cwd, sessionId.isEmpty() ? null : sessionId));
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException(SESSION_ALREADY_LINKED);
        }
    }

    public RunDiscovery discover(Run run, Group group, AgentSession session) {
        return resolve(run, group, session, Path.of(run.workspaceDir()), false).discovery();
    }

    private Resolved resolve(Run run, Group group, AgentSession configured, Path manifestRoot, boolean claim) {
        var externalLogs = new ExternalAgentLogs(properties);
        if (run.sessionMarker() == null || (configured != null && configured.sessionId() != null)) {
            var manifest = DelegatedSessions.read(manifestRoot);
            if (Files.notExists(manifestRoot.resolve(DelegatedSessions.MANIFEST), LinkOption.NOFOLLOW_LINKS)
                    && Files.exists(Path.of(run.workspaceDir()).resolve(DelegatedSessions.MANIFEST), LinkOption.NOFOLLOW_LINKS)) {
                manifest = new DelegatedSessions.Manifest(List.of(), List.of("독립 위임 세션 목록을 수집본에 보존할 수 없습니다."));
            }
            return new Resolved(configured, discover(run, group, configured, manifest, claim, null, externalLogs), null,
                    run.sessionMarker() == null ? "WORKSPACE_LOGS" : "MANUAL");
        }
        Instant cutoff = run.sessionCutoff() == null ? Instant.now() : run.sessionCutoff();
        var matched = AutomaticSessions.find(properties.homePath().resolve(".session-events"), run, group.agent(), configured,
                cutoff, externalLogs, properties.toHostPath(Path.of(run.workspaceDir())));
        if (matched.main() == null) {
            return new Resolved(null, new RunDiscovery(new Discovery(List.of(), List.of(), List.of()), List.of(),
                    matched.manifest().warnings(), false), cutoff, null);
        }
        var found = discover(run, group, matched.main(), matched.manifest(), claim, cutoff, externalLogs);
        if (claim && found.main().total() > 0 && run.sessionCutoff() == null) {
            store.fixSessionCutoff(run.id(), cutoff);
        }
        return new Resolved(matched.main(), found, cutoff, matched.identification());
    }

    private RunDiscovery discover(Run run, Group group, AgentSession session, DelegatedSessions.Manifest manifest, boolean claim,
            Instant cutoff, ExternalAgentLogs externalLogs) {
        List<String> otherWorkspaces = session != null || !manifest.links().isEmpty() ? otherWorkspaces(run) : List.of();
        Discovery main = session == null ? discoverDirect(run)
                : discoverLink(run, group.agent(), session, externalLogs, otherWorkspaces, cutoff);
        if (session != null) {
            main = checkOwnership(run, group.agent(), session, main, claim);
        }
        var warnings = new ArrayList<>(manifest.warnings());
        var delegated = new ArrayList<LinkedDiscovery>();
        var delegateFiles = new HashSet<Path>();
        for (var link : manifest.links()) {
            Discovery logs;
            if (session != null && group.agent().equals(link.agent()) && link.session().sessionId().equals(session.sessionId())) {
                logs = new Discovery(List.of(), List.of(), List.of("메인 세션을 독립 위임으로 다시 등록할 수 없습니다."));
            } else {
                logs = discoverLink(run, link.agent(), link.session(), externalLogs, otherWorkspaces, cutoff);
                delegateFiles.addAll(logs.codex());
                logs.claude().forEach(source -> delegateFiles.add(source.file()));
                logs = checkOwnership(run, link.agent(), link.session(), logs, claim);
            }
            delegated.add(new LinkedDiscovery(link, logs));
            for (String warning : logs.warnings()) {
                warnings.add(link.agent() + " " + link.session().sessionId() + " · " + warning);
            }
        }
        if (session == null && !delegateFiles.isEmpty()) {
            main = new Discovery(main.codex().stream().filter(p -> !delegateFiles.contains(p)).toList(),
                    main.claude().stream().filter(s -> !delegateFiles.contains(s.file())).toList(), main.warnings());
        }
        boolean complete = main.warnings().isEmpty() && warnings.isEmpty() && delegated.stream().allMatch(item -> item.logs().total() > 0);
        warnings.addAll(main.warnings());
        return new RunDiscovery(main, List.copyOf(delegated), List.copyOf(warnings), complete);
    }

    private static Discovery discoverLink(Run run, String agent, AgentSession session, ExternalAgentLogs externalLogs,
            List<String> otherWorkspaces, Instant cutoff) {
        if (isOtherWorkspace(session.cwd(), otherWorkspaces)) {
            return new Discovery(List.of(), List.of(), List.of(OTHER_RUN_WORKSPACE));
        }
        return externalLogs.discover(run, agent, session, cutoff);
    }

    private List<String> otherWorkspaces(Run run) {
        return store.otherWorkspaces(run.id()).stream().map(Path::of).map(properties::toHostPath)
                .map(ExternalAgentLogs::hostPath).toList();
    }

    private static boolean isOtherWorkspace(String cwd, List<String> otherWorkspaces) {
        String normalized = ExternalAgentLogs.hostPath(cwd);
        return otherWorkspaces.stream().anyMatch(path -> normalized.equals(path) || normalized.startsWith(path + "/"));
    }

    private Discovery checkOwnership(Run run, String agent, AgentSession session, Discovery logs, boolean claim) {
        if (session.sessionId() != null
                && (store.agentSessionOwnedByAnotherRun(run.id(), agent, session.sessionId())
                    || (claim && logs.total() > 0 && !store.claimCollectedAgentSession(run.id(), agent, session.sessionId())))) {
            return alreadyLinked();
        }
        return logs;
    }

    private static Discovery alreadyLinked() {
        return new Discovery(List.of(), List.of(), List.of(SESSION_ALREADY_LINKED));
    }

    /** 작업 공간 경로와 cwd가 일치하는 세션 로그를 찾는다. */
    private Discovery discoverDirect(Run run) {
        String hostWorkspace = properties.toHostPath(Path.of(run.workspaceDir()));
        String target = Files2.normalizePath(hostWorkspace);
        List<Path> codex = new ArrayList<>();
        if (notBlank(properties.codexSessionsDir())) {
            Path root = Path.of(properties.codexSessionsDir());
            if (Files.isDirectory(root)) {
                try (Stream<Path> s = Files.walk(root)) {
                    s.filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                            .filter(p -> modifiedAfter(p, run.sessionBaseline()))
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
                    s.filter(p -> p.getFileName().toString().endsWith(".jsonl")).filter(p -> modifiedAfter(p, run.sessionBaseline())).sorted().forEach(p -> {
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
        return new Discovery(codex, claude, List.of());
    }

    /** 동시 제출(중복 클릭)로 같은 수집 폴더를 공유하지 않도록 직렬화한다. */
    @Transactional
    public synchronized long collect(Run run, Group group) {
        run = store.lockRunForCollection(run.id());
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
        Path statusLine = Path.of(WorkspaceService.MEASURE_DIR, WorkspaceService.CLAUDE_USAGE_FILE);
        Path source = base.resolve("source");
        Files2.copyTree(workspace, source, relative -> Files2.notBuildOutput(relative) && !relative.equals(statusLine));

        Resolved resolved = resolve(run, group, store.agentSession(run.id()).orElse(null), source, true);
        AgentSession session = resolved.session();
        Instant cutoff = resolved.cutoff();
        RunDiscovery discovery = resolved.discovery();
        Discovery found = discovery.main();
        List<Map<String, Object>> sources = new ArrayList<>();
        LogCopies copies = copyLogs(found, base.resolve("logs"), sources, cutoff);
        ParsedLog parsed = parse(group.agent(), copies);
        boolean codexAgent = "codex".equals(group.agent());
        if (codexAgent ? !copies.claude().isEmpty() : !copies.codex().isEmpty()) {
            parsed.warnings.add("연결되지 않은 다른 에이전트 기록이 같은 작업 공간에서 발견돼 측정에서 제외했습니다.");
        }
        Path usageFile = workspace.resolve(statusLine);
        List<RateSample> samples = statusSamples(usageFile, base.resolve("logs"), sources, parsed, session, cutoff);
        parsed.warnings.addAll(discovery.warnings());
        int logCount = codexAgent ? copies.codex().size() : copies.claude().size();
        if (logCount == 0 && session == null && cutoff == null) {
            parsed.warnings.add("작업 공간 경로와 일치하는 " + group.agentName() + " 로그를 찾지 못함");
        }
        Map<String, Object> metrics = metrics(parsed, samples);
        if (!discovery.delegated().isEmpty()) {
            addDelegatedMetrics(discovery.delegated(), base.resolve("logs/delegated"), usageFile, sources, parsed, metrics, cutoff);
        }
        metrics.put("workspaceHostPath", properties.toHostPath(workspace));
        if (session != null) {
            metrics.put("agentCwd", session.cwd());
            metrics.put("linkedAgentSessionId", session.sessionId());
        }
        if (resolved.identification() != null) {
            metrics.put("sessionIdentification", resolved.identification());
        }
        if (cutoff != null) {
            metrics.put("measurementCutoff", cutoff.toString());
        }
        metrics.put("collectedAt", Instant.now().toString());
        String status = logCount > 0 && discovery.complete() ? "COLLECTED" : "INCOMPLETE";
        long id = store.createCollection(run.id(), status, Json.write(metrics), Json.write(sources), source.toString());
        store.updateRunStatus(run.id(), "COLLECTED".equals(status) ? "COLLECTED" : "COLLECTION_INCOMPLETE");
        store.addEvent(run.id(), "COLLECTED", "수집 #" + seq + " " + status + ", 로그 " + discovery.total() + "개");
        return id;
    }

    private void addDelegatedMetrics(List<LinkedDiscovery> delegated, Path logDir, Path usageFile, List<Map<String, Object>> sources,
            ParsedLog main, Map<String, Object> metrics, Instant cutoff) {
        Map<String, ParsedLog> providerTotals = new LinkedHashMap<>();
        accumulateTokens(providerTotals, main);
        List<Map<String, Object>> reports = new ArrayList<>();
        for (LinkedDiscovery item : delegated) {
            var link = item.link();
            Path dir = logDir.resolve(link.agent()).resolve(link.session().sessionId());
            LogCopies logs = copyLogs(item.logs(), dir, sources, cutoff);
            ParsedLog parsed = parse(link.agent(), logs);
            parsed.warnings.addAll(item.logs().warnings());
            accumulateTokens(providerTotals, parsed);
            reports.add(Map.of("agent", link.agent(), "sessionId", link.session().sessionId(), "cwd", link.session().cwd(),
                    "status", item.logs().total() > 0 ? "COLLECTED" : "NOT_COLLECTED",
                    "metrics", metrics(parsed, statusSamples(usageFile, dir, sources, parsed, link.session(), cutoff))));
        }
        Map<String, Object> tokens = new LinkedHashMap<>();
        providerTotals.forEach((provider, total) -> tokens.put(provider, MetricsBuilder.tokens(total)));
        metrics.put("providerTokens", tokens);
        metrics.put("delegatedSessions", reports);
    }

    private static void accumulateTokens(Map<String, ParsedLog> totals, ParsedLog log) {
        ParsedLog total = totals.computeIfAbsent(log.provider, ParsedLog::new);
        total.tokensFound |= log.tokensFound;
        total.inputTokens += log.inputTokens;
        total.cachedInputTokens += log.cachedInputTokens;
        total.cacheWriteTokens += log.cacheWriteTokens;
        total.outputTokens += log.outputTokens;
        total.reasoningTokens += log.reasoningTokens;
    }

    private LogCopies copyLogs(Discovery found, Path dest, List<Map<String, Object>> sources, Instant cutoff) {
        List<Path> codexCopies = new ArrayList<>();
        for (Path file : found.codex()) {
            codexCopies.add(copyLog(file, dest.resolve("codex"), sources, "codex", "session", cutoff));
        }
        List<ClaudeLogParser.Source> claudeCopies = new ArrayList<>();
        for (ClaudeLogParser.Source source : found.claude()) {
            Path dir = dest.resolve(source.subagent() ? "claude/subagents" : "claude");
            Path copy = copyLog(source.file(), dir, sources, "claude-code", source.subagent() ? "subagent" : "session", cutoff);
            claudeCopies.add(new ClaudeLogParser.Source(copy, source.subagent()));
        }
        return new LogCopies(codexCopies, claudeCopies);
    }

    private static ParsedLog parse(String agent, LogCopies copies) {
        return "codex".equals(agent) ? new CodexLogParser().parse(copies.codex()) : new ClaudeLogParser().parse(copies.claude());
    }

    private List<RateSample> statusSamples(Path file, Path dest, List<Map<String, Object>> sources, ParsedLog log, AgentSession session, Instant cutoff) {
        if (!"anthropic".equals(log.provider) || log.sessions.isEmpty() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        Set<String> mainIds = session != null ? Set.of(session.sessionId()) : log.sessions.stream()
                .filter(s -> "session".equals(s.kind())).map(ParsedLog.Session::sessionId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Path copy = copyStatusLine(file, dest.resolve("claude-statusline"), sources, mainIds, session == null, cutoff);
        return copy == null ? List.of() : readStatusLine(copy);
    }

    private static Map<String, Object> metrics(ParsedLog parsed, List<RateSample> samples) {
        Map<String, Object> metrics = MetricsBuilder.build(parsed, samples, "openai".equals(parsed.provider) ? CODEX_USAGE : CLAUDE_USAGE);
        metrics.put("sessions", parsed.sessions.stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("file", s.file());
            m.put("sessionId", s.sessionId());
            m.put("kind", s.kind());
            m.put("firstAt", s.firstAt() == null ? null : s.firstAt().toString());
            m.put("lastAt", s.lastAt() == null ? null : s.lastAt().toString());
            return m;
        }).toList());
        return metrics;
    }

    private Path copyLog(Path file, Path destDir, List<Map<String, Object>> sources, String provider, String kind, Instant cutoff) {
        try {
            Files.createDirectories(destDir);
            Path dest = destDir.resolve(file.getFileName());
            if (Files.exists(dest)) {
                dest = Files.createTempDirectory(destDir, "session-").resolve(file.getFileName());
            }
            if (cutoff == null) {
                Files.copy(file, dest);
            } else {
                SessionLogSnapshot.copy(file, dest, cutoff);
            }
            recordSource(file, dest, sources, provider, kind);
            return dest;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path copyStatusLine(Path file, Path destDir, List<Map<String, Object>> sources, Set<String> sessionIds,
            boolean allowLegacySamples, Instant cutoff) {
        try (var lines = Files.lines(file)) {
            List<String> selected = lines.filter(line -> belongsToStatusLineSession(line, sessionIds, allowLegacySamples, cutoff)).toList();
            if (selected.isEmpty()) {
                return null;
            }
            Path dest = destDir.resolve(file.getFileName());
            Files2.writeString(dest, String.join("\n", selected) + "\n");
            recordSource(file, dest, sources, "claude-code", "statusline");
            return dest;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean belongsToStatusLineSession(String line, Set<String> sessionIds, boolean allowLegacySamples,
            Instant cutoff) {
        try {
            var row = Json.tree(line);
            Instant at = CodexLogParser.parseInstant(row.path("ts").asString(null));
            if (cutoff != null && (at == null || at.isAfter(cutoff))) {
                return false;
            }
            String id = row.path("sessionId").asString(null);
            return id == null ? allowLegacySamples : sessionIds.contains(id);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void recordSource(Path file, Path dest, List<Map<String, Object>> sources, String provider, String kind) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("provider", provider);
        m.put("kind", kind);
        m.put("originalPath", file.toString());
        m.put("storedPath", runRelative(dest));
        m.put("sha256", Files2.sha256(dest));
        m.put("bytes", Files.size(dest));
        sources.add(m);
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
