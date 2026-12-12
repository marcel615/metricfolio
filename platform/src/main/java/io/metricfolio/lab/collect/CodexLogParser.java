package io.metricfolio.lab.collect;

import io.metricfolio.lab.support.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Codex 세션 로그(~/.codex/sessions/**\/rollout-*.jsonl) 파서.
 *
 * <ul>
 * <li>토큰: 세션별 마지막 token_count.info.total_token_usage 합계</li>
 * <li>사용률: token_count.rate_limits.primary(5시간)·secondary(주간) used_percent, resets_at</li>
 * <li>사용자 턴: task_started의 turn_trigger = user(현재) 또는 composer·exec(이전). 중단된 턴을 이어받는 daemon_recovery도 작업 시간에 포함한다. 종료는 같은 turn_id의 task_complete/turn_aborted</li>
 * <li>사용자 메시지: item_completed(UserMessage), 구형 로그는 event_msg user_message</li>
 * <li>도구: response_item function_call·custom_tool_call·local_shell_call·web_search_call, 위임: spawn_agent</li>
 * <li>Skill: 도구 입력·명령에서 SKILL.md 경로 읽기를 감지(Codex 로그에 Skill 전용 이벤트가 없음)</li>
 * </ul>
 */
public class CodexLogParser {

    static final Pattern SKILL_PATH = Pattern.compile("([A-Za-z0-9_.:-]+)[\\\\/]+SKILL\\.md");
    /** 사용자가 시작한 턴의 turn_trigger. composer·exec는 이전 Codex, user는 현재 Codex(codex-tui)가 기록한다. */
    private static final Set<String> USER_TURN_TRIGGERS = Set.of("user", "composer", "exec");
    /**
     * 사용자 요청을 이어서 처리하는 턴. 서버 재시작 등으로 중단된 사용자 턴을 Codex가 이어받아(daemon_recovery) 같은 요청의 작업을 계속하므로
     * 에이전트 작업 시간에는 포함하되, 사용자가 새로 시작한 턴이 아니므로 재작업으로 세지 않는다.
     */
    private static final Set<String> CONTINUATION_TURN_TRIGGERS = Set.of("daemon_recovery");
    /** 사용자 입력이 아니라 에이전트 내부 동작으로 시작한 턴(자동 검토)이라 작업 시간에 넣지 않는다. */
    private static final Set<String> NON_USER_TURN_TRIGGERS = Set.of("guardian_review");
    private static final Set<String> DELEGATION_TOOLS = Set.of("spawn_agent");
    private static final Set<String> TOOL_CALL_TYPES = Set.of("function_call", "custom_tool_call", "local_shell_call", "web_search_call");

    public ParsedLog parse(List<Path> files) {
        ParsedLog log = new ParsedLog("openai");
        Set<String> seenCalls = new HashSet<>();
        for (Path file : files) {
            parseFile(file, log, seenCalls);
        }
        log.rateSamples.sort((a, b) -> a.at().compareTo(b.at()));
        log.turns.sort((a, b) -> a.start().compareTo(b.start()));
        log.userMessages.sort(Instant::compareTo);
        return log;
    }

    /** 세션 파일의 첫 줄(session_meta)에서 cwd를 읽는다. */
    public static String sessionCwd(Path file) {
        JsonNode header = sessionHeader(file);
        return header == null ? null : header.path("payload").path("cwd").asString(null);
    }

    static JsonNode sessionHeader(Path file) {
        try (var lines = Files.lines(file)) {
            return lines.findFirst().map(Json::tree).orElse(null);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void parseFile(Path file, ParsedLog log, Set<String> seenCalls) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String sessionId = null;
        Instant first = null;
        Instant last = null;
        JsonNode lastTotal = null;
        Map<String, Instant> openTurns = new HashMap<>();
        Set<String> continuationTurns = new HashSet<>();
        boolean legacyUserMessages = false;
        List<Instant> legacy = new ArrayList<>();
        // 하위 에이전트(자동 검토 guardian, spawn_agent) 세션은 부모와 cwd가 같다. 토큰·도구 사용은 포함하되
        // 그 안의 지시 메시지와 턴은 사용자 입력이 아니므로 개입·작업 시간에 넣지 않는다.
        boolean subagent = false;
        boolean hasSessionHeader = false;
        Set<String> unknownTriggers = new HashSet<>();
        long historyStart = 0;
        int userMessagesBefore = log.userMessages.size();
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode j;
            try {
                j = Json.tree(line);
            } catch (RuntimeException e) {
                log.warnings.add("Codex 로그 줄 해석 실패: " + file.getFileName());
                continue;
            }
            String type = j.path("type").asString("");
            JsonNode p = j.path("payload");
            if ("session_meta".equals(type)) {
                if (hasSessionHeader) {
                    continue;
                }
                hasSessionHeader = true;
                sessionId = p.path("id").asString(p.path("session_id").asString(null));
                subagent = isSubagent(p);
                if (subagent) {
                    historyStart = p.path("subagent_history_start_ordinal").asLong(0);
                }
            } else if (j.path("ordinal").asLong(Long.MAX_VALUE) < historyStart) {
                // Codex can copy the parent's transcript into a child's rollout.
                continue;
            }
            Instant at = parseInstant(j.path("timestamp").asString(null));
            if (at != null) {
                first = first == null ? at : first;
                last = at;
            }
            String ptype = p.path("type").asString("");
            if ("event_msg".equals(type)) {
                switch (ptype) {
                    case "token_count" -> {
                        JsonNode total = p.path("info").path("total_token_usage");
                        if (total.isObject()) {
                            lastTotal = total;
                        }
                        JsonNode rl = p.path("rate_limits");
                        if (rl.isObject() && at != null) {
                            JsonNode five = window(rl, 300, "primary");
                            JsonNode week = window(rl, 10080, "secondary");
                            log.rateSamples.add(new ParsedLog.RateSample(at, num(five.path("used_percent")), lng(five.path("resets_at")),
                                    num(week.path("used_percent")), lng(week.path("resets_at")), "codex token_count.rate_limits"));
                        }
                    }
                    case "task_started" -> {
                        JsonNode attribution = p.path("turn_attribution");
                        String trigger = attribution.path("turn_trigger").asString(null);
                        if (subagent) {
                            // 하위 에이전트 세션의 턴은 사용자 입력이 아니다.
                        } else if (isUserTurnTrigger(trigger) || CONTINUATION_TURN_TRIGGERS.contains(trigger)) {
                            String turnId = p.path("turn_id").asString(attribution.path("turn_id").asString("?"));
                            openTurns.put(turnId, at);
                            if (!isUserTurnTrigger(trigger)) {
                                continuationTurns.add(turnId);
                            }
                        } else if (!NON_USER_TURN_TRIGGERS.contains(trigger) && unknownTriggers.add(trigger)) {
                            // 새 Codex 버전이 trigger 이름을 바꾸면 작업 시간이 조용히 사라진다. 제외한 사실을 경고로 남긴다.
                            log.warnings.add("알 수 없는 Codex 턴 trigger '" + trigger + "'의 턴은 에이전트 작업 시간에서 제외했습니다: " + file.getFileName());
                        }
                    }
                    case "task_complete", "turn_aborted" -> {
                        String turnId = p.path("turn_id").asString("?");
                        Instant start = openTurns.remove(turnId);
                        if (start != null && at != null) {
                            log.turns.add(new ParsedLog.Turn(start, at, !continuationTurns.contains(turnId)));
                        }
                    }
                    case "item_completed" -> handleItem(p.path("item"), at, log, subagent);
                    case "user_message" -> {
                        legacyUserMessages = !subagent;
                        if (at != null) {
                            legacy.add(at);
                        }
                    }
                    default -> {
                    }
                }
            } else if ("response_item".equals(type) && TOOL_CALL_TYPES.contains(ptype)) {
                // Forked subagent context can repeat the parent's original tool calls.
                String call = p.path("call_id").asString(p.path("id").asString(""));
                if (call.isBlank() || seenCalls.add(call)) {
                    handleResponseItem(p, ptype, log);
                }
            }
        }
        for (Map.Entry<String, Instant> open : openTurns.entrySet()) {
            Instant start = open.getValue();
            if (start != null && last != null) {
                log.turns.add(new ParsedLog.Turn(start, last, !continuationTurns.contains(open.getKey())));
                log.warnings.add("종료 이벤트가 없는 Codex 턴을 파일 마지막 기록 시각으로 마감: " + file.getFileName());
            }
        }
        // 이 파일에 새 형식 사용자 메시지가 없을 때만 구형 user_message를 쓴다(파일마다 판단).
        if (legacyUserMessages && log.userMessages.size() == userMessagesBefore) {
            log.userMessages.addAll(legacy);
        }
        if (lastTotal != null) {
            log.tokensFound = true;
            log.inputTokens += lastTotal.path("input_tokens").asLong(0);
            log.cachedInputTokens += lastTotal.path("cached_input_tokens").asLong(0);
            log.cacheWriteTokens += lastTotal.path("cache_write_input_tokens").asLong(0);
            log.outputTokens += lastTotal.path("output_tokens").asLong(0);
            log.reasoningTokens += lastTotal.path("reasoning_output_tokens").asLong(0);
        }
        log.sessions.add(new ParsedLog.Session(file.getFileName().toString(), sessionId, subagent ? "subagent" : "session", first, last));
    }

    static boolean isUserTurnTrigger(String trigger) {
        return trigger == null || USER_TURN_TRIGGERS.contains(trigger);
    }

    static boolean isSubagent(JsonNode meta) {
        String source = meta.path("thread_source").asString("");
        return meta.path("source").path("subagent").isObject()
                || meta.path("source").path("subagent").isString()
                || "subagent".equals(source) || "guardian_review".equals(source);
    }

    /** window_minutes로 5시간·주간 창을 고르고, 값이 없으면 기존 위치(primary/secondary)를 쓴다. */
    private static JsonNode window(JsonNode rl, int minutes, String fallback) {
        for (String key : new String[] {"primary", "secondary"}) {
            if (rl.path(key).path("window_minutes").asInt(-1) == minutes) {
                return rl.path(key);
            }
        }
        JsonNode f = rl.path(fallback);
        return f.has("window_minutes") ? tools.jackson.databind.node.MissingNode.getInstance() : f;
    }

    static boolean hasFirstPromptMarker(Path file, String marker, Instant cutoff) {
        try (var lines = Files.lines(file)) {
            var iterator = lines.iterator();
            while (iterator.hasNext()) {
                JsonNode row;
                try {
                    row = Json.tree(iterator.next());
                } catch (RuntimeException e) {
                    continue;
                }
                if (!"event_msg".equals(row.path("type").asString(""))) {
                    continue;
                }
                JsonNode payload = row.path("payload");
                JsonNode item = payload.path("item");
                String type = payload.path("type").asString("");
                String message;
                if ("item_completed".equals(type) && "UserMessage".equals(item.path("type").asString(""))) {
                    var content = new StringBuilder();
                    for (JsonNode part : item.path("content")) {
                        content.append(part.path("text").asString(""));
                    }
                    message = content.toString();
                } else if ("user_message".equals(type)) {
                    message = payload.path("message").asString("");
                } else {
                    continue;
                }
                Instant at = parseInstant(row.path("timestamp").asString(null));
                if (at == null || at.isAfter(cutoff)) {
                    return false;
                }
                String prefix = "[Metricfolio run " + marker + "]";
                // Copying from a Markdown-rendered view can preserve its hard-break backslash.
                return message.equals(prefix) || message.startsWith(prefix + "\n") || message.startsWith(prefix + "\r\n")
                        || message.startsWith(prefix + "\\\n") || message.startsWith(prefix + "\\\r\n");
            }
        } catch (IOException | UncheckedIOException e) {
            return false;
        }
        return false;
    }

    private void handleItem(JsonNode item, Instant at, ParsedLog log, boolean subagent) {
        String itemType = item.path("type").asString("");
        if ("UserMessage".equals(itemType) && at != null && !subagent) {
            log.userMessages.add(at);
        } else if ("CommandExecution".equals(itemType)) {
            detectSkills(item.path("command").toString(), log);
        }
    }

    private void handleResponseItem(JsonNode p, String ptype, ParsedLog log) {
        switch (ptype) {
            case "function_call" -> {
                String name = p.path("name").asString("function");
                log.tool(name);
                if (DELEGATION_TOOLS.contains(name)) {
                    log.delegations.add(name);
                }
                detectSkills(p.path("arguments").asString(""), log);
            }
            case "custom_tool_call" -> {
                log.tool(p.path("name").asString("custom"));
                detectSkills(p.path("input").asString(""), log);
            }
            case "local_shell_call" -> log.tool("local_shell");
            case "web_search_call" -> log.tool("web_search");
            default -> {
            }
        }
    }

    private void detectSkills(String text, ParsedLog log) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Set<String> found = new LinkedHashSet<>();
        Matcher m = SKILL_PATH.matcher(text);
        while (m.find()) {
            found.add(m.group(1));
        }
        log.skillSequence.addAll(found);
    }

    static Instant parseInstant(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Double num(JsonNode n) {
        return n.isNumber() ? n.asDouble() : null;
    }

    private static Long lng(JsonNode n) {
        return n.isNumber() ? n.asLong() : null;
    }
}
