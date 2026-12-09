package io.metricfolio.lab.collect;

import io.metricfolio.lab.support.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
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
 * <li>사용자 턴: task_started의 turn_trigger = composer, 종료는 같은 turn_id의 task_complete/turn_aborted</li>
 * <li>사용자 메시지: item_completed(UserMessage), 구형 로그는 event_msg user_message</li>
 * <li>도구: response_item function_call·custom_tool_call·local_shell_call·web_search_call, 위임: spawn_agent</li>
 * <li>Skill: 도구 입력·명령에서 SKILL.md 경로 읽기를 감지(Codex 로그에 Skill 전용 이벤트가 없음)</li>
 * </ul>
 */
public class CodexLogParser {

    static final Pattern SKILL_PATH = Pattern.compile("([A-Za-z0-9_.:-]+)[\\\\/]+SKILL\\.md");
    private static final Set<String> DELEGATION_TOOLS = Set.of("spawn_agent");

    public ParsedLog parse(List<Path> files) {
        ParsedLog log = new ParsedLog("openai");
        for (Path file : files) {
            parseFile(file, log);
        }
        log.rateSamples.sort((a, b) -> a.at().compareTo(b.at()));
        log.turns.sort((a, b) -> a.start().compareTo(b.start()));
        log.userMessages.sort(Instant::compareTo);
        return log;
    }

    /** 세션 파일의 첫 줄(session_meta)에서 cwd를 읽는다. */
    public static String sessionCwd(Path file) {
        try (var lines = Files.lines(file)) {
            return lines.findFirst().map(Json::tree).map(j -> j.path("payload").path("cwd").asString(null)).orElse(null);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void parseFile(Path file, ParsedLog log) {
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
        boolean legacyUserMessages = false;
        List<Instant> legacy = new ArrayList<>();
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
            Instant at = parseInstant(j.path("timestamp").asString(null));
            if (at != null) {
                first = first == null ? at : first;
                last = at;
            }
            String type = j.path("type").asString("");
            JsonNode p = j.path("payload");
            String ptype = p.path("type").asString("");
            if ("session_meta".equals(type)) {
                sessionId = p.path("id").asString(p.path("session_id").asString(null));
            } else if ("event_msg".equals(type)) {
                switch (ptype) {
                    case "token_count" -> {
                        JsonNode total = p.path("info").path("total_token_usage");
                        if (total.isObject()) {
                            lastTotal = total;
                        }
                        JsonNode rl = p.path("rate_limits");
                        if (rl.isObject() && at != null) {
                            log.rateSamples.add(new ParsedLog.RateSample(at, num(rl.path("primary").path("used_percent")),
                                    lng(rl.path("primary").path("resets_at")), num(rl.path("secondary").path("used_percent")),
                                    lng(rl.path("secondary").path("resets_at")), "codex token_count.rate_limits"));
                        }
                    }
                    case "task_started" -> {
                        JsonNode attribution = p.path("turn_attribution");
                        String trigger = attribution.path("turn_trigger").asString(null);
                        if (trigger == null || "composer".equals(trigger)) {
                            openTurns.put(p.path("turn_id").asString(attribution.path("turn_id").asString("?")), at);
                        }
                    }
                    case "task_complete", "turn_aborted" -> {
                        Instant start = openTurns.remove(p.path("turn_id").asString("?"));
                        if (start != null && at != null) {
                            log.turns.add(new ParsedLog.Turn(start, at));
                        }
                    }
                    case "item_completed" -> handleItem(p.path("item"), at, log);
                    case "user_message" -> {
                        legacyUserMessages = true;
                        if (at != null) {
                            legacy.add(at);
                        }
                    }
                    default -> {
                    }
                }
            } else if ("response_item".equals(type)) {
                handleResponseItem(p, ptype, log);
            }
        }
        for (Instant start : openTurns.values()) {
            if (start != null && last != null) {
                log.turns.add(new ParsedLog.Turn(start, last));
                log.warnings.add("종료 이벤트가 없는 Codex 턴을 파일 마지막 기록 시각으로 마감: " + file.getFileName());
            }
        }
        if (legacyUserMessages && log.userMessages.isEmpty()) {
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
        log.sessions.add(new ParsedLog.Session(file.getFileName().toString(), sessionId, "session", first, last));
    }

    private void handleItem(JsonNode item, Instant at, ParsedLog log) {
        String itemType = item.path("type").asString("");
        if ("UserMessage".equals(itemType) && at != null) {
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
