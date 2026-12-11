package io.metricfolio.lab.web;

import java.text.DecimalFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 템플릿 표시 도우미. 값이 없으면 0 대신 '—'(미수집)를 표시한다. */
@Component("fmt")
public class Fmt {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("PREPARING", "준비 중"), Map.entry("PREPARED", "작업 공간 준비"), Map.entry("PREPARE_FAILED", "준비 실패"),
            Map.entry("SUBMITTED", "수행 완료 표시"), Map.entry("COLLECTED", "수집 완료"), Map.entry("COLLECTION_INCOMPLETE", "수집 불완전"),
            Map.entry("NOT_COLLECTED", "미수집"), Map.entry("NOT_COMPARABLE", "비교 불가"), Map.entry("RUNNING", "실행 중"),
            Map.entry("COMPLETED", "완료"), Map.entry("ERROR", "오류"), Map.entry("PASSED", "통과"), Map.entry("FAILED", "실패"),
            Map.entry("NOT_RUN", "미실행"), Map.entry("SKIPPED", "건너뜀"), Map.entry("NO_TESTS", "테스트 없음"),
            Map.entry("MEASURED", "측정"), Map.entry("NOT_MEASURED", "미측정"), Map.entry("NOT_APPLICABLE", "해당 없음"),
            Map.entry("MET", "충족"), Map.entry("NOT_MET", "미충족"), Map.entry("UNVERIFIED", "미검증"), Map.entry("INCOMPLETE", "불완전"),
            Map.entry("BUILDING", "빌드 중"), Map.entry("STARTING", "시작 중"), Map.entry("STOPPED", "중지"),
            Map.entry("DELETING", "삭제 중"), Map.entry("DELETE_FAILED", "삭제 실패"), Map.entry("RESETTING", "초기화 중"),
            Map.entry("RESET_FAILED", "초기화 실패"));

    public String label(Object status) {
        if (status == null) {
            return "—";
        }
        return LABELS.getOrDefault(status.toString(), status.toString());
    }

    public String tone(Object status) {
        if (status == null) {
            return "muted";
        }
        return switch (status.toString()) {
            case "PASSED", "MET", "COLLECTED", "COMPLETED", "MEASURED", "RUNNING" -> "good";
            case "FAILED", "NOT_MET", "ERROR", "PREPARE_FAILED", "DELETE_FAILED", "RESET_FAILED" -> "bad";
            case "NOT_COMPARABLE", "COLLECTION_INCOMPLETE", "INCOMPLETE", "NO_TESTS", "BUILDING", "STARTING", "SUBMITTED", "DELETING", "RESETTING" -> "warn";
            default -> "muted";
        };
    }

    public String duration(Object seconds) {
        if (!(seconds instanceof Number n)) {
            return "—";
        }
        long total = Math.round(n.doubleValue());
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        return h > 0 ? h + "시간 " + m + "분 " + s + "초" : m + "분 " + s + "초";
    }

    /** 에이전트 작업 시간과 그 차이는 모든 화면에서 분·초로 표시한다(내부 저장·계산 단위는 초). */
    public String agentTime(Object seconds) {
        if (!(seconds instanceof Number n)) {
            return "—";
        }
        long total = Math.round(n.doubleValue());
        return total / 60 + "분 " + total % 60 + "초";
    }

    /** from에서 to로의 시간 차이(to - from). 양수는 to가 더 오래 걸렸다는 뜻이다. 한쪽이라도 없으면 비교하지 않는다. */
    public String timeDelta(Object from, Object to) {
        if (!(from instanceof Number a) || !(to instanceof Number b)) {
            return "—";
        }
        long diff = Math.round(b.doubleValue()) - Math.round(a.doubleValue());
        long abs = Math.abs(diff);
        return (diff > 0 ? "+" : diff < 0 ? "-" : "") + abs / 60 + "분 " + abs % 60 + "초";
    }

    public String cell(Object value, String kind) {
        return "time".equals(kind) ? agentTime(value) : num(value);
    }

    public String num(Object value) {
        if (!(value instanceof Number n)) {
            return "—";
        }
        return new DecimalFormat("#,##0.##").format(n.doubleValue());
    }

    public String pct(Object value) {
        return value instanceof Number ? num(value) + "%" : "—";
    }

    public String pp(Object value) {
        if (!(value instanceof Number n)) {
            return "—";
        }
        return (n.doubleValue() > 0 ? "+" : "") + num(value) + "%p";
    }

    public String time(Object value) {
        if (value instanceof Instant i) {
            return TIME.format(i);
        }
        if (value instanceof String s && !s.isBlank()) {
            try {
                return TIME.format(Instant.parse(s));
            } catch (RuntimeException e) {
                return s;
            }
        }
        return "—";
    }

    public String epoch(Object value) {
        return value instanceof Number n ? TIME.format(Instant.ofEpochSecond(n.longValue())) : "—";
    }

    /** 두 값 중 큰 값 대비 막대 너비(%). 값이 없으면 0. */
    public int bar(Object value, Object other) {
        if (!(value instanceof Number a)) {
            return 0;
        }
        double b = other instanceof Number o ? o.doubleValue() : 0;
        double max = Math.max(a.doubleValue(), b);
        return max <= 0 ? 0 : (int) Math.round(a.doubleValue() * 100 / max);
    }

    public List<String> windows() {
        return List.of("fiveHour", "weekly");
    }

    public List<String> sides() {
        return List.of("left", "right");
    }

    public List<List<String>> codeFields() {
        return io.metricfolio.lab.review.ReviewContract.CRITERIA.stream()
                .map(c -> List.of(c.key(), c.title())).toList();
    }

    public List<List<String>> userFields() {
        return List.of(List.of("visual", "시각적 완성도"), List.of("usability", "사용 편의성"), List.of("interaction", "인터랙션 및 반응성"),
                List.of("stability", "동작 안정성"), List.of("satisfaction", "전체 만족도"));
    }

    /** 비교 표 행: 표시 이름, 값 경로, 원천(metrics|summary), 표시 형식(time|num). 사용자 개입·재작업·전체 경과 시간은 표시하지 않는다. */
    public List<List<String>> compareRows() {
        return List.of(
                List.of("에이전트 작업 시간", "time.agentWorkSeconds", "metrics", "time"),
                List.of("출력 토큰", "tokens.output", "metrics", "num"),
                List.of("입력 토큰", "tokens.input", "metrics", "num"),
                List.of("5시간 사용률 변화(%p)", "usage.fiveHour.deltaPp", "metrics", "num"),
                List.of("주간 사용률 변화(%p)", "usage.weekly.deltaPp", "metrics", "num"),
                List.of("도구 호출", "process.toolCalls", "metrics", "num"),
                List.of("요구사항 충족률(%)", "requirementRate", "summary", "num"),
                List.of("공통 테스트 통과율(%)", "commonPassRate", "summary", "num"));
    }

    @SuppressWarnings("unchecked")
    public Object get(Object map, String path) {
        Object cur = map;
        for (String key : path.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m)) {
                return null;
            }
            cur = ((Map<String, Object>) m).get(key);
        }
        return cur;
    }
}
