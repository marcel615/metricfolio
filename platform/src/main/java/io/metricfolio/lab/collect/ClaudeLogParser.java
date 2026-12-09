package io.metricfolio.lab.collect;

import io.metricfolio.lab.support.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Claude Code 대화 기록(~/.claude/projects/&lt;encoded-cwd&gt;/*.jsonl, 하위 에이전트는 &lt;session&gt;/subagents/*.jsonl) 파서.
 *
 * <ul>
 * <li>토큰: assistant 메시지 usage를 message.id 기준으로 중복 제거해 합산(입력·캐시 생성·캐시 읽기·출력·thinking)</li>
 * <li>사용자 메시지: 메인 기록의 type=user 중 isMeta·tool_result·명령 출력이 아닌 입력</li>
 * <li>턴: 사용자 메시지부터 다음 사용자 메시지 전 마지막 assistant 기록까지</li>
 * <li>도구: tool_use 이름, Skill은 Skill 도구 input.skill, 위임은 Agent/Task 도구</li>
 * <li>사용률: 대화 기록에 없음. statusLine 스냅샷(.metricfolio/claude-usage.jsonl)을 별도로 읽는다.</li>
 * </ul>
 */
public class ClaudeLogParser {

    private static final Set<String> DELEGATION_TOOLS = Set.of("Agent", "Task");

    public record Source(Path file, boolean subagent) {
    }

    public ParsedLog parse(List<Source> files) {
        ParsedLog log = new ParsedLog("anthropic");
        Set<String> seenMessages = new HashSet<>();
        Set<String> seenCalls = new HashSet<>();
        for (Source source : files) {
            parseFile(source, log, seenMessages, seenCalls);
        }
        log.turns.sort((a, b) -> a.start().compareTo(b.start()));
        log.userMessages.sort(Instant::compareTo);
        return log;
    }

    /** 기록에서 처음 나타나는 cwd. */
    public static String firstCwd(Path file) {
        try (var lines = Files.lines(file)) {
            return lines.limit(50).map(l -> {
                try {
                    return Json.tree(l).path("cwd").asString(null);
                } catch (RuntimeException e) {
                    return null;
                }
            }).filter(c -> c != null && !c.isBlank()).findFirst().orElse(null);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Claude Code의 프로젝트 디렉터리 이름 규칙: 영숫자가 아닌 문자를 '-'로 바꾼다. */
    public static String encodeProjectDir(String cwd) {
        return cwd.replaceAll("[^A-Za-z0-9]", "-");
    }

    private void parseFile(Source source, ParsedLog log, Set<String> seenMessages, Set<String> seenCalls) {
        List<String> lines;
        try {
            lines = Files.readAllLines(source.file());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String sessionId = null;
        Instant first = null;
        Instant last = null;
        List<Instant> prompts = new ArrayList<>();
        // 턴: 열린 턴이 없을 때의 사용자 요청으로 시작하고, 도구 호출 없는 최종 응답(stop_reason=end_turn) 또는 사용자 중단으로 끝난다.
        // 진행 중에 들어온 사용자 메시지는 개입으로만 세고 새 턴을 만들지 않는다(Codex의 task_started/task_complete와 같은 의미).
        Instant open = null;
        boolean openByUser = true;
        Instant lastAssistant = null;
        boolean main = !source.subagent();
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode j;
            try {
                j = Json.tree(line);
            } catch (RuntimeException e) {
                log.warnings.add("Claude 기록 줄 해석 실패: " + source.file().getFileName());
                continue;
            }
            String type = j.path("type").asString("");
            if (!"user".equals(type) && !"assistant".equals(type)) {
                continue;
            }
            Instant at = CodexLogParser.parseInstant(j.path("timestamp").asString(null));
            if (at != null) {
                first = first == null ? at : first;
                last = at;
            }
            sessionId = sessionId == null ? j.path("sessionId").asString(null) : sessionId;
            JsonNode message = j.path("message");
            boolean sidechain = j.path("isSidechain").asBoolean(false);
            if ("assistant".equals(type)) {
                if (main && !sidechain && at != null) {
                    lastAssistant = at;
                    if (open != null && isFinalResponse(j, message)) {
                        log.turns.add(new ParsedLog.Turn(open, at, openByUser));
                        open = null;
                    }
                }
                String id = message.path("id").asString(j.path("requestId").asString(j.path("uuid").asString("")));
                JsonNode usage = message.path("usage");
                if (usage.isObject() && seenMessages.add(id)) {
                    log.tokensFound = true;
                    log.inputTokens += usage.path("input_tokens").asLong(0);
                    log.cacheWriteTokens += usage.path("cache_creation_input_tokens").asLong(0);
                    log.cachedInputTokens += usage.path("cache_read_input_tokens").asLong(0);
                    log.outputTokens += usage.path("output_tokens").asLong(0);
                    log.reasoningTokens += usage.path("output_tokens_details").path("thinking_tokens").asLong(0);
                }
                for (JsonNode c : message.path("content")) {
                    if ("tool_use".equals(c.path("type").asString(""))) {
                        String call = c.path("id").asString("");
                        if (!call.isBlank() && !seenCalls.add(call)) {
                            continue;
                        }
                        String name = c.path("name").asString("tool");
                        log.tool(name);
                        if ("Skill".equals(name)) {
                            log.skillSequence.add(c.path("input").path("skill").asString(c.path("input").path("command").asString("?")));
                        } else if (DELEGATION_TOOLS.contains(name)) {
                            log.delegations.add(c.path("input").path("subagent_type").asString(c.path("input").path("description").asString(name)));
                        }
                    }
                }
            } else if (main && !sidechain && at != null) {
                if (isInterruption(j, message)) {
                    if (open != null) {
                        log.turns.add(new ParsedLog.Turn(open, at, openByUser));
                        open = null;
                    }
                } else if (isUserPrompt(j, message)) {
                    prompts.add(at);
                    if (open == null) {
                        open = at;
                        openByUser = true;
                    }
                } else if (open == null && isBackgroundNotification(message)) {
                    // 백그라운드 작업 완료 알림으로 에이전트가 다시 일하는 구간도 작업 시간이다(사용자 메시지로는 세지 않음).
                    open = at;
                    openByUser = false;
                }
            }
        }
        if (main) {
            log.userMessages.addAll(prompts);
            if (open != null) {
                // 완료 기록 없이 끝난 턴은 마지막 응답 시각까지로 본다.
                log.turns.add(new ParsedLog.Turn(open, lastAssistant != null && lastAssistant.isAfter(open) ? lastAssistant : open, openByUser));
            }
        }
        log.sessions.add(new ParsedLog.Session(source.file().getFileName().toString(), sessionId,
                source.subagent() ? "subagent" : "session", first, last));
    }

    /**
     * 턴을 끝내는 응답: 도구 호출을 기다리지 않는 최종 응답(end_turn, max_tokens, stop_sequence, refusal 등)과
     * API 오류·사용량 한도로 기록되는 합성 응답. 이후 사용자 입력까지의 대기는 작업 시간에서 빠진다.
     */
    static boolean isFinalResponse(JsonNode entry, JsonNode message) {
        if (entry.path("isApiErrorMessage").asBoolean(false) || "<synthetic>".equals(message.path("model").asString(""))) {
            return true;
        }
        String stop = message.path("stop_reason").asString("");
        return !stop.isEmpty() && !"tool_use".equals(stop) && !"pause_turn".equals(stop);
    }

    /** 최상위 텍스트만 모은다(도구 결과 본문은 에이전트가 읽은 파일 내용일 수 있으므로 제외). */
    private static String texts(JsonNode message) {
        JsonNode content = message.path("content");
        if (content.isString()) {
            return content.asString();
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode c : content) {
            if ("text".equals(c.path("type").asString(""))) {
                sb.append(c.path("text").asString("")).append(' ');
            }
        }
        return sb.toString();
    }

    /** 사용자 중단 표시. 도구 결과와 함께 오는 형식도 있으므로 모든 최상위 텍스트에서 찾는다. */
    static boolean isInterruption(JsonNode entry, JsonNode message) {
        return texts(message).contains("[Request interrupted");
    }

    static boolean isBackgroundNotification(JsonNode message) {
        return texts(message).stripLeading().startsWith("<task-notification>");
    }

    static boolean isUserPrompt(JsonNode entry, JsonNode message) {
        // 자동·수동 압축 요약은 사용자가 입력한 메시지가 아니다.
        if (entry.path("isMeta").asBoolean(false) || entry.path("isCompactSummary").asBoolean(false) || entry.has("toolUseResult")) {
            return false;
        }
        JsonNode content = message.path("content");
        String text;
        if (content.isString()) {
            text = content.asString();
        } else if (content.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode c : content) {
                String ct = c.path("type").asString("");
                if ("tool_result".equals(ct)) {
                    return false;
                }
                if ("text".equals(ct)) {
                    sb.append(c.path("text").asString(""));
                }
            }
            text = sb.toString();
            if (text.isEmpty()) {
                return false;
            }
        } else {
            return false;
        }
        String t = text.stripLeading();
        return !(t.startsWith("<local-command-stdout>") || t.startsWith("<local-command-stderr>") || t.startsWith("<local-command-caveat>")
                || t.startsWith("<bash-stdout>") || t.startsWith("<bash-stderr>") || t.startsWith("[Request interrupted")
                || t.startsWith("<task-notification>") || t.startsWith("<system-reminder>"));
    }
}
