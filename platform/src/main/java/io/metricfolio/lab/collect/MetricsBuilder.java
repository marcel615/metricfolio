package io.metricfolio.lab.collect;

import io.metricfolio.lab.collect.ParsedLog.RateSample;
import io.metricfolio.lab.collect.ParsedLog.Turn;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 합의된 측정 정의(2026-12-09 사용자 결정 D4)를 적용한다.
 *
 * <ul>
 * <li>에이전트 작업 시간: 각 사용자 메시지부터 해당 에이전트 응답 완료까지 구간의 합(구간 겹침은 합집합). 비교 기준이다.
 * 사용자 입력 대기는 제외되지만 작업 중 권한 승인 대기는 로그로 구분할 수 없어 포함된다.</li>
 * <li>전체 경과 시간: 첫 사용자 메시지부터 마지막 완료까지(참고용).</li>
 * <li>개입: 첫 프롬프트 이후 사용자 메시지 수. 재작업: 첫 완료 이후 시작한 추가 사용자 턴 수.</li>
 * <li>구독 사용률: 첫 관측값을 시작값, 마지막 관측값을 종료값으로 사용한다. 한도 초기화(resets_at 변경) 시 비교 불가.</li>
 * </ul>
 * 값이 없으면 0이나 추정값을 쓰지 않고 NOT_COLLECTED와 사유를 기록한다.
 */
public final class MetricsBuilder {

    static final long RESET_TOLERANCE_SECONDS = 120;

    private MetricsBuilder() {
    }

    public static Map<String, Object> build(ParsedLog log, List<RateSample> extraSamples, String usageSourceNote) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("provider", log.provider);
        m.put("time", time(log));
        m.put("tokens", tokens(log));
        List<RateSample> samples = new ArrayList<>(log.rateSamples);
        // statusLine은 세션이 열려 있는 동안 계속 기록되므로 측정 구간(첫 프롬프트 ~ 마지막 완료, 여유 60초) 안의 표본만 쓴다.
        Instant from = log.userMessages.stream().min(Instant::compareTo).orElse(null);
        Instant to = log.turns.stream().map(Turn::end).max(Instant::compareTo).orElse(null);
        extraSamples.stream()
                .filter(x -> from == null || to == null || (!x.at().isBefore(from.minusSeconds(60)) && !x.at().isAfter(to.plusSeconds(60))))
                .forEach(samples::add);
        samples.sort((a, b) -> a.at().compareTo(b.at()));
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("fiveHour", window(samples, RateSample::fiveHourPct, RateSample::fiveHourResetsAt, "5시간"));
        usage.put("weekly", window(samples, RateSample::weeklyPct, RateSample::weeklyResetsAt, "주간"));
        usage.put("samples", samples.size());
        usage.put("source", usageSourceNote);
        m.put("usage", usage);
        m.put("interaction", interaction(log));
        m.put("process", process(log));
        m.put("warnings", log.warnings);
        return m;
    }

    static Map<String, Object> time(ParsedLog log) {
        Map<String, Object> t = new LinkedHashMap<>();
        if (log.turns.isEmpty()) {
            t.put("status", "NOT_COLLECTED");
            t.put("reason", "사용자 턴 기록 없음");
            return t;
        }
        Instant first = log.turns.stream().map(Turn::start).min(Instant::compareTo).orElseThrow();
        Instant last = log.turns.stream().map(Turn::end).max(Instant::compareTo).orElseThrow();
        t.put("status", "COLLECTED");
        t.put("agentWorkSeconds", unionSeconds(log.turns));
        t.put("elapsedSeconds", Duration.between(first, last).toMillis() / 1000.0);
        t.put("firstPromptAt", first.toString());
        t.put("lastCompletionAt", last.toString());
        t.put("turns", log.turns.size());
        t.put("note", "에이전트 작업 시간은 사용자 입력 대기를 제외하고, 작업 중 권한 승인 대기는 구분할 수 없어 포함한다.");
        return t;
    }

    static double unionSeconds(List<Turn> turns) {
        List<Turn> sorted = new ArrayList<>(turns);
        sorted.sort((a, b) -> a.start().compareTo(b.start()));
        long millis = 0;
        Instant curStart = null;
        Instant curEnd = null;
        for (Turn t : sorted) {
            if (curStart == null) {
                curStart = t.start();
                curEnd = t.end();
            } else if (!t.start().isAfter(curEnd)) {
                curEnd = t.end().isAfter(curEnd) ? t.end() : curEnd;
            } else {
                millis += Duration.between(curStart, curEnd).toMillis();
                curStart = t.start();
                curEnd = t.end();
            }
        }
        if (curStart != null) {
            millis += Duration.between(curStart, curEnd).toMillis();
        }
        return millis / 1000.0;
    }

    static Map<String, Object> tokens(ParsedLog log) {
        Map<String, Object> t = new LinkedHashMap<>();
        if (!log.tokensFound) {
            t.put("status", "NOT_COLLECTED");
            t.put("reason", "토큰 사용 기록 없음");
            return t;
        }
        t.put("status", "COLLECTED");
        t.put("input", log.inputTokens);
        t.put("cachedInput", log.cachedInputTokens);
        t.put("cacheWrite", log.cacheWriteTokens);
        t.put("output", log.outputTokens);
        t.put("reasoning", log.reasoningTokens);
        if ("openai".equals(log.provider)) {
            t.put("definition", "OpenAI: input은 cachedInput을 포함하고 output은 reasoning을 포함한다.");
        } else {
            t.put("definition", "Anthropic: input은 캐시 제외 입력, cacheWrite는 캐시 생성, cachedInput은 캐시 읽기, reasoning은 output에 포함된 thinking 토큰이다.");
        }
        return t;
    }

    static Map<String, Object> window(List<RateSample> samples, Function<RateSample, Double> pct, Function<RateSample, Long> resets,
            String label) {
        Map<String, Object> w = new LinkedHashMap<>();
        List<RateSample> usable = samples.stream().filter(s -> pct.apply(s) != null).toList();
        if (usable.isEmpty()) {
            w.put("status", "NOT_COLLECTED");
            w.put("reason", label + " 사용률 관측값 없음");
            return w;
        }
        RateSample start = usable.get(0);
        RateSample end = usable.get(usable.size() - 1);
        w.put("start", pct.apply(start));
        w.put("end", pct.apply(end));
        w.put("startAt", start.at().toString());
        w.put("endAt", end.at().toString());
        w.put("resetsAtStart", resets.apply(start));
        w.put("resetsAtEnd", resets.apply(end));
        w.put("observations", usable.size());
        Long r0 = resets.apply(start);
        Long r1 = resets.apply(end);
        boolean reset = r0 != null && r1 != null && Math.abs(r1 - r0) > RESET_TOLERANCE_SECONDS;
        boolean dropped = pct.apply(end) < pct.apply(start);
        if (reset || dropped) {
            w.put("status", "NOT_COMPARABLE");
            w.put("reason", "측정 중 " + label + " 한도 초기화" + (reset ? "(resets_at 변경)" : "(사용률 감소)"));
            return w;
        }
        w.put("status", "COLLECTED");
        w.put("deltaPp", round(pct.apply(end) - pct.apply(start)));
        if (usable.size() == 1) {
            w.put("note", "관측값 1개: 시작·종료가 같은 시점");
        }
        return w;
    }

    static Map<String, Object> interaction(ParsedLog log) {
        Map<String, Object> i = new LinkedHashMap<>();
        if (log.userMessages.isEmpty()) {
            i.put("status", "NOT_COLLECTED");
            i.put("reason", "사용자 메시지 기록 없음");
            return i;
        }
        i.put("status", "COLLECTED");
        i.put("userMessages", log.userMessages.size());
        i.put("interventions", log.userMessages.size() - 1);
        Instant firstCompletion = log.turns.stream().map(Turn::end).min(Instant::compareTo).orElse(null);
        if (firstCompletion == null) {
            // 턴 경계를 알 수 없으면 0이 아니라 미수집으로 둔다.
            i.put("reworkNote", "턴 완료 기록이 없어 재작업 미수집");
        } else {
            i.put("rework", log.turns.stream().filter(t -> t.userInitiated() && t.start().isAfter(firstCompletion)).count());
        }
        i.put("definition", "개입 = 첫 프롬프트 이후 사용자 메시지 수(진행 중 입력 포함), 재작업 = 첫 턴이 끝난(완료 또는 중단) 뒤 시작한 추가 사용자 턴 수");
        return i;
    }

    static Map<String, Object> process(ParsedLog log) {
        Map<String, Object> p = new LinkedHashMap<>();
        Map<String, Integer> skills = new LinkedHashMap<>();
        log.skillSequence.forEach(s -> skills.merge(s, 1, Integer::sum));
        p.put("skills", skills);
        p.put("skillSequence", log.skillSequence);
        p.put("skillDetection", "openai".equals(log.provider)
                ? "Codex: 도구 입력·명령의 SKILL.md 경로 읽기 감지(Skill 전용 이벤트 없음)"
                : "Claude Code: Skill 도구 호출");
        p.put("tools", log.tools);
        p.put("toolCalls", log.tools.values().stream().mapToInt(Integer::intValue).sum());
        p.put("delegations", log.delegations.size());
        p.put("delegationTargets", log.delegations);
        return p;
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
