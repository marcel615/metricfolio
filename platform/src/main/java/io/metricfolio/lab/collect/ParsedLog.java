package io.metricfolio.lab.collect;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 공급자별 로그에서 추출한 원시 측정값. 계산 정의는 MetricsBuilder가 적용한다. */
public class ParsedLog {

    /** 에이전트 작업 구간. userInitiated가 false면 백그라운드 알림 등으로 이어진 작업이라 재작업으로 세지 않는다. */
    public record Turn(Instant start, Instant end, boolean userInitiated) {

        public Turn(Instant start, Instant end) {
            this(start, end, true);
        }
    }

    /** 한 시점의 구독 사용률 관측값(원본 단위: %, resetsAt은 epoch 초). */
    public record RateSample(Instant at, Double fiveHourPct, Long fiveHourResetsAt, Double weeklyPct, Long weeklyResetsAt, String source) {
    }

    public record Session(String file, String sessionId, String kind, Instant firstAt, Instant lastAt) {
    }

    public final String provider;
    public final List<Session> sessions = new ArrayList<>();
    public boolean tokensFound;
    public long inputTokens;
    public long cachedInputTokens;
    public long cacheWriteTokens;
    public long outputTokens;
    public long reasoningTokens;
    public final List<Instant> userMessages = new ArrayList<>();
    public final List<Turn> turns = new ArrayList<>();
    public final Map<String, Integer> tools = new LinkedHashMap<>();
    public final List<String> skillSequence = new ArrayList<>();
    public final List<String> delegations = new ArrayList<>();
    public final List<RateSample> rateSamples = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();

    public ParsedLog(String provider) {
        this.provider = provider;
    }

    void tool(String name) {
        tools.merge(name, 1, Integer::sum);
    }
}
