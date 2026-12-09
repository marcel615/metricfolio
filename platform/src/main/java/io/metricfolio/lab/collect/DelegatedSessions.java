package io.metricfolio.lab.collect;

import io.metricfolio.lab.store.Records.AgentSession;
import io.metricfolio.lab.support.Json;
import io.metricfolio.lab.workspace.WorkspaceService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/** Run-local links supplied by the agent that actually starts the independent CLI sessions. */
final class DelegatedSessions {

    static final Path MANIFEST = Path.of(WorkspaceService.MEASURE_DIR, "delegated-sessions.jsonl");

    record Link(String agent, AgentSession session) {
    }

    record Manifest(List<Link> links, List<String> warnings) {
    }

    private DelegatedSessions() {
    }

    static Manifest read(Path workspace) {
        Path file = workspace.resolve(MANIFEST);
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            return new Manifest(List.of(), List.of());
        }
        var links = new LinkedHashMap<String, Link>();
        var warnings = new ArrayList<String>();
        try {
            if (!Files.isDirectory(file.getParent(), LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 256 * 1024) {
                return new Manifest(List.of(), List.of("독립 위임 세션 목록은 256 KiB 이하의 일반 파일이어야 합니다."));
            }
            try (var lines = Files.lines(file)) {
                int lineNumber = 0;
                for (String line : (Iterable<String>) lines::iterator) {
                    lineNumber++;
                    if (line.isBlank()) {
                        continue;
                    }
                    Link link = parse(line);
                    if (link == null) {
                        warnings.add("독립 위임 세션 목록 " + lineNumber + "행의 공급자, 실행 경로 또는 세션 ID가 잘못됐습니다.");
                        continue;
                    }
                    String key = link.agent() + "/" + link.session().sessionId();
                    if (!links.containsKey(key)) {
                        links.put(key, link);
                    } else if (links.get(key) != null && !links.get(key).session().equals(link.session())) {
                        links.put(key, null);
                        warnings.add("독립 위임 세션 ID에 실행 경로가 여러 개 기록됐습니다: " + link.session().sessionId());
                    }
                }
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            return new Manifest(List.of(), List.of("독립 위임 세션 목록을 읽지 못했습니다."));
        }
        return new Manifest(links.values().stream().filter(java.util.Objects::nonNull).toList(), List.copyOf(warnings));
    }

    private static Link parse(String line) {
        try {
            var row = Json.tree(line);
            String agent = row.path("agent").asString("");
            String cwd = row.path("cwd").asString("").strip();
            String id = row.path("sessionId").asString("").strip().toLowerCase(Locale.ROOT);
            if (("codex".equals(agent) || "claude-code".equals(agent)) && validCwd(cwd) && validId(id)) {
                return new Link(agent, new AgentSession(ExternalAgentLogs.hostPath(cwd), id));
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    static boolean validCwd(String cwd) {
        return cwd.length() <= 4096 && cwd.chars().noneMatch(Character::isISOControl) && ExternalAgentLogs.isAbsoluteHostPath(cwd);
    }

    static boolean validId(String id) {
        return id.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    }
}
