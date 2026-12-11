package io.metricfolio.lab.collect;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import io.metricfolio.lab.LabProperties;
import io.metricfolio.lab.collect.CollectionService.Discovery;
import io.metricfolio.lab.store.Records.AgentSession;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.support.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;

/** Resolves a validated session identity and its native descendants. */
final class ExternalAgentLogs {

    private record CodexSession(Path file, String id, String cwd, Instant startedAt, boolean child, String parentId) {
    }

    private record ClaudeSession(String id, String cwd, Instant startedAt) {
    }

    private record CodexIndex(Map<String, List<CodexSession>> byId, Map<String, List<CodexSession>> byParent) {
    }

    private final LabProperties properties;
    private CodexIndex codexIndex;

    ExternalAgentLogs(LabProperties properties) {
        this.properties = properties;
    }

    Discovery discover(Run run, String agent, AgentSession link, Instant cutoff) {
        if (link.sessionId() == null) {
            return missing("외부 실행의 메인 세션 ID를 저장하세요.");
        }
        return switch (agent) {
            case "codex" -> codex(run, link, cutoff);
            case "claude-code" -> claude(run, link, cutoff);
            default -> missing("외부 로그 수집을 지원하지 않는 에이전트입니다.");
        };
    }

    private Discovery codex(Run run, AgentSession link, Instant cutoff) {
        Path root = directory(properties.codexSessionsDir());
        if (root == null) {
            return missing("Codex 세션 로그 디렉터리를 읽을 수 없습니다.");
        }
        List<CodexSession> roots = codexSessions(root, link.sessionId());
        if (roots.size() != 1) {
            return unmatched(roots.size());
        }
        CodexSession main = roots.getFirst();
        if (main.child()) {
            return missing("저장한 ID가 Codex 하위 세션의 ID입니다. 메인 세션 ID를 저장하세요.");
        }
        if (!matches(run, link, main.cwd(), main.startedAt()) || afterCutoff(main.startedAt(), cutoff)) {
            return mismatched();
        }
        List<Path> files = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        var seen = new HashSet<String>();
        var pending = new ArrayDeque<CodexSession>();
        pending.add(main);
        while (!pending.isEmpty()) {
            CodexSession session = pending.removeFirst();
            if (!seen.add(session.id()) || afterCutoff(session.startedAt(), cutoff)) {
                continue;
            }
            if (codexIndex.byId().get(session.id()).size() != 1) {
                warnings.add("같은 ID의 Codex 하위 세션 로그가 여러 개여서 제외했습니다: " + session.id());
                continue;
            }
            files.add(session.file());
            pending.addAll(codexIndex.byParent().getOrDefault(session.id(), List.of()));
        }
        return new Discovery(List.copyOf(files), List.of(), List.copyOf(warnings));
    }

    private List<CodexSession> codexSessions(Path root, String sessionId) {
        if (codexIndex == null) {
            codexIndex = indexCodex(root);
        }
        return codexIndex.byId().getOrDefault(sessionId, List.of());
    }

    boolean hasCodexFirstPromptMarker(Run run, AgentSession link, Instant cutoff) {
        Path root = directory(properties.codexSessionsDir());
        if (root == null) {
            return false;
        }
        List<CodexSession> sessions = codexSessions(root, link.sessionId());
        if (sessions.size() != 1) {
            return false;
        }
        CodexSession session = sessions.getFirst();
        return !session.child() && matches(run, link, session.cwd(), session.startedAt())
                && CodexLogParser.hasFirstPromptMarker(session.file(), run.sessionMarker(), cutoff);
    }

    /** Codex 로그에서 하위(에이전트가 만든) 세션으로 확인되는지. 로그를 찾지 못하면 하위가 아닌 것으로 본다. */
    boolean isCodexNativeChild(String agent, String sessionId) {
        Path root = directory(properties.codexSessionsDir());
        if (!"codex".equals(agent) || root == null) {
            return false;
        }
        List<CodexSession> sessions = codexSessions(root, sessionId);
        return sessions.size() == 1 && sessions.getFirst().child();
    }

    private static CodexIndex indexCodex(Path root) {
        Map<String, List<CodexSession>> byId = new HashMap<>();
        Map<String, List<CodexSession>> byParent = new HashMap<>();
        try (var paths = Files.walk(root)) {
            paths.filter(ExternalAgentLogs::isJsonl).sorted().forEach(file -> {
                CodexSession session = codexSession(file);
                if (session != null) {
                    byId.computeIfAbsent(session.id(), ignored -> new ArrayList<>()).add(session);
                    if (session.child() && session.parentId() != null) {
                        byParent.computeIfAbsent(session.parentId(), ignored -> new ArrayList<>()).add(session);
                    }
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new CodexIndex(byId, byParent);
    }

    private Discovery claude(Run run, AgentSession link, Instant cutoff) {
        Path root = directory(properties.claudeProjectsDir());
        if (root == null) {
            return missing("Claude Code 프로젝트 로그 디렉터리를 읽을 수 없습니다.");
        }
        List<Path> mains;
        try (var dirs = Files.list(root)) {
            mains = dirs.filter(p -> Files.isDirectory(p, NOFOLLOW_LINKS))
                    .map(p -> p.resolve(link.sessionId() + ".jsonl")).filter(ExternalAgentLogs::isJsonl).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (mains.size() != 1) {
            return unmatched(mains.size());
        }
        Path main = mains.getFirst();
        ClaudeSession identity = claudeSession(main);
        if (identity == null || !link.sessionId().equals(identity.id())
                || !matches(run, link, identity.cwd(), identity.startedAt()) || afterCutoff(identity.startedAt(), cutoff)) {
            return mismatched();
        }
        List<ClaudeLogParser.Source> files = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        files.add(new ClaudeLogParser.Source(main, false));
        Path sessionDir = main.resolveSibling(link.sessionId());
        Path children = sessionDir.resolve("subagents");
        if (Files.isDirectory(sessionDir, NOFOLLOW_LINKS) && Files.isDirectory(children, NOFOLLOW_LINKS)) {
            try (var entries = Files.list(children)) {
                entries.filter(ExternalAgentLogs::isJsonl).sorted().forEach(file -> {
                    ClaudeSession child = claudeSession(file);
                    if (child != null && link.sessionId().equals(child.id())) {
                        if (!afterCutoff(child.startedAt(), cutoff)) {
                            files.add(new ClaudeLogParser.Source(file, true));
                        }
                    } else {
                        warnings.add("메인 세션 ID를 확인할 수 없는 Claude Code 하위 로그를 제외했습니다: " + file.getFileName());
                    }
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return new Discovery(List.of(), List.copyOf(files), List.copyOf(warnings));
    }

    private static CodexSession codexSession(Path file) {
        JsonNode header = CodexLogParser.sessionHeader(file);
        if (header == null || !"session_meta".equals(header.path("type").asString(""))) {
            return null;
        }
        JsonNode meta = header.path("payload");
        String id = meta.path("id").asString(meta.path("session_id").asString(null));
        if (id == null) {
            return null;
        }
        String parent = meta.path("parent_thread_id").asString(
                meta.path("source").path("subagent").path("thread_spawn").path("parent_thread_id").asString(null));
        Instant started = CodexLogParser.parseInstant(meta.path("timestamp").asString(header.path("timestamp").asString(null)));
        return new CodexSession(file, id, meta.path("cwd").asString(null), started, CodexLogParser.isSubagent(meta), parent);
    }

    private static ClaudeSession claudeSession(Path file) {
        try (Stream<String> lines = Files.lines(file)) {
            return lines.map(ExternalAgentLogs::claudeIdentity).filter(row -> row != null).findFirst().orElse(null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ClaudeSession claudeIdentity(String line) {
        try {
            JsonNode row = Json.tree(line);
            String id = row.path("sessionId").asString(null);
            String cwd = row.path("cwd").asString(null);
            Instant started = CodexLogParser.parseInstant(row.path("timestamp").asString(null));
            return id == null || cwd == null || started == null ? null : new ClaudeSession(id, cwd, started);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean afterCutoff(Instant at, Instant cutoff) {
        return cutoff != null && (at == null || at.isAfter(cutoff));
    }

    private static boolean matches(Run run, AgentSession link, String cwd, Instant startedAt) {
        return cwd != null && hostPath(link.cwd()).equals(hostPath(cwd)) && startedAt != null && !startedAt.isBefore(run.sessionBaseline());
    }

    static String hostPath(String cwd) {
        boolean windows = cwd.matches("^[A-Za-z]:[/\\\\].*") || cwd.startsWith("\\\\") || cwd.startsWith("//");
        String path = windows ? cwd.replace('\\', '/') : cwd;
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return windows ? path.toLowerCase(Locale.ROOT) : path;
    }

    static boolean isAbsoluteHostPath(String cwd) {
        return cwd.startsWith("/") || cwd.matches("^[A-Za-z]:[/\\\\].*") || cwd.startsWith("\\\\");
    }

    private static Path directory(String configured) {
        Path path = configured == null || configured.isBlank() ? null : Path.of(configured);
        return path != null && Files.isDirectory(path) ? path : null;
    }

    private static boolean isJsonl(Path file) {
        return file.getFileName().toString().endsWith(".jsonl") && Files.isRegularFile(file, NOFOLLOW_LINKS);
    }

    private static Discovery unmatched(int count) {
        return missing(count == 0 ? "저장한 메인 세션 ID의 로그를 찾지 못했습니다."
                : "같은 메인 세션 ID의 로그가 여러 개여서 연결하지 않았습니다.");
    }

    private static Discovery mismatched() {
        return missing("메인 로그의 세션 ID, 실행 경로 또는 시작 시각을 확인하지 못했습니다. 작업 공간 준비 후 시작한 새 세션인지 확인하세요.");
    }

    private static Discovery missing(String warning) {
        return new Discovery(List.of(), List.of(), List.of(warning));
    }
}
