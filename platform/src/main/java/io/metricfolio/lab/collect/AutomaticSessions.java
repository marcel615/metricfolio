package io.metricfolio.lab.collect;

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
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Joins provider hook identities using Windows process IDs paired with process creation times. */
final class AutomaticSessions {

    record Key(String agent, String id) {
    }

    record Event(Key key, String cwd, Instant at, String kind, String marker, String process,
            String parent, String parentCodexThread) {
        AgentSession session() {
            return new AgentSession(cwd, key.id());
        }
    }

    record Match(AgentSession main, DelegatedSessions.Manifest manifest) {
    }

    static Match find(Path directory, Run run, String agent, AgentSession configured, Instant until, ExternalAgentLogs logs) {
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) {
            return missing("Windows 세션 수집 훅을 먼저 설정하세요.");
        }
        List<Event> events;
        try (var files = Files.list(directory)) {
            events = files.filter(p -> p.getFileName().toString().endsWith(".json")
                    && Files.isRegularFile(p, NOFOLLOW_LINKS))
                    .map(AutomaticSessions::read).filter(Objects::nonNull)
                    .filter(e -> !e.at().isAfter(until)).sorted(Comparator.comparing(Event::at)).toList();
        } catch (IOException | UncheckedIOException e) {
            return missing("Windows 세션 수집 기록을 읽지 못했습니다.");
        }

        var prompted = new HashSet<Key>();
        var candidates = new ArrayList<Event>();
        for (Event event : events) {
            if (!"prompt".equals(event.kind()) || !prompted.add(event.key())) {
                continue;
            }
            if (event.key().agent().equals(agent) && !event.at().isBefore(run.createdAt())
                    && events.stream().anyMatch(start -> "start".equals(start.kind()) && start.key().equals(event.key())
                            && !start.at().isBefore(run.createdAt()) && !start.at().isAfter(event.at()))
                    && (configured == null || sameCwd(configured.cwd(), event.cwd()))
                    && (run.sessionMarker().equals(event.marker())
                        || (event.marker() == null && "codex".equals(agent)
                            && logs.hasCodexFirstPromptMarker(run, event.session(), until)))) {
                candidates.add(event);
            }
        }
        if (candidates.size() != 1) {
            return missing(candidates.isEmpty() ? "새 세션의 첫 요청에 실행 프롬프트를 보내면 해당 세션이 감지됩니다."
                    : "같은 실행 프롬프트를 받은 세션이 여러 개여서 연결할 수 없습니다.");
        }

        Event main = candidates.getFirst();
        var pending = new ArrayDeque<Event>();
        var seen = new HashSet<Key>();
        var links = new ArrayList<DelegatedSessions.Link>();
        var warnings = new ArrayList<String>();
        pending.add(main);
        seen.add(main.key());
        while (!pending.isEmpty()) {
            Event owner = pending.removeFirst();
            if (owner.process() == null) {
                warnings.add("독립 CLI의 부모 관계를 확인할 Windows 프로세스 정보가 없습니다.");
                continue;
            }
            for (Event child : events) {
                if (!"start".equals(child.kind()) || child.at().isBefore(owner.at())
                        || child.process() == null || child.process().equals(owner.process())
                        || !owner.process().equals(child.parent()) || seen.contains(child.key())) {
                    continue;
                }
                List<Key> owners = events.stream()
                        .filter(e -> owner.process().equals(e.process()) && !e.at().isAfter(child.at()))
                        .map(Event::key).distinct().toList();
                Key parent = owners.size() == 1 ? owners.getFirst() : owners.stream()
                        .filter(key -> "codex".equals(key.agent()) && key.id().equals(child.parentCodexThread()))
                        .findFirst().orElse(null);
                if (parent == null) {
                    String warning = "부모 프로세스를 여러 세션이 공유해 위임 세션을 연결하지 못했습니다: " + child.key().id();
                    if (!warnings.contains(warning)) {
                        warnings.add(warning);
                    }
                } else if (owner.key().equals(parent)) {
                    seen.add(child.key());
                    links.add(new DelegatedSessions.Link(child.key().agent(), child.session()));
                    pending.add(child);
                }
            }
        }
        return new Match(main.session(), new DelegatedSessions.Manifest(List.copyOf(links), List.copyOf(warnings)));
    }

    private static boolean sameCwd(String a, String b) {
        return ExternalAgentLogs.hostPath(a).equals(ExternalAgentLogs.hostPath(b));
    }

    private static Event read(Path path) {
        try {
            var row = Json.tree(Files.readString(path));
            String agent = row.path("agent").asString("");
            String id = row.path("sessionId").asString("").toLowerCase(Locale.ROOT);
            String cwd = row.path("cwd").asString("");
            String kind = row.path("kind").asString("");
            Instant at = CodexLogParser.parseInstant(row.path("at").asString(null));
            if (at == null || !DelegatedSessions.validId(id) || !DelegatedSessions.validCwd(cwd)
                    || !("codex".equals(agent) || "claude-code".equals(agent))
                    || !("start".equals(kind) || "prompt".equals(kind))) {
                return null;
            }
            return new Event(new Key(agent, id), cwd, at, kind, row.path("marker").asString(null),
                    row.path("process").asString(null), row.path("parent").asString(null),
                    row.path("parentCodexThread").asString(null));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Match missing(String warning) {
        return new Match(null, new DelegatedSessions.Manifest(List.of(), List.of(warning)));
    }
}
