package io.metricfolio.lab.review;

import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Collection;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.store.Records.Validation;
import io.metricfolio.lab.support.Files2;
import io.metricfolio.lab.support.Json;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 독립 리뷰용 평가 패키지를 만들고(비교군 식별 정보 제외), 리뷰 결과 JSON을 계약에 따라 검증해 저장한다.
 * 유효하지 않은 결과는 오류와 함께 보존하되 평가로 사용하지 않는다.
 */
@Service
public class ReviewService {

    /** 비교군·워크플로우를 드러낼 수 있는 파일과 측정 파일은 패키지에서 제외한다. */
    static final Set<String> IDENTITY_FILES = Set.of("agents.md", "agents.override.md", "claude.md", "claude.local.md", "gemini.md");
    static final Set<String> IDENTITY_DIRS = Set.of(".claude", ".codex", ".agents", ".metricfolio", ".cursor", ".github", ".hansam-cycle",
            ".hansam-worktrees", ".vscode");
    static final Set<String> SKIP_FILES = Set.of("package-lock.json", "pnpm-lock.yaml", "yarn.lock");
    static final Set<String> TEXT_EXT = Set.of("java", "ts", "tsx", "js", "jsx", "mjs", "cjs", "css", "scss", "html", "json", "md", "xml",
            "yml", "yaml", "properties", "sql", "txt", "svg", "gitignore");
    static final long MAX_FILE_BYTES = 300_000;

    private final LabStore store;

    public ReviewService(LabStore store) {
        this.store = store;
    }

    public static boolean includeInPackage(Path relative) {
        if (!Files2.notBuildOutput(relative)) {
            return false;
        }
        for (Path part : relative) {
            if (IDENTITY_DIRS.contains(part.toString().toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        String rel = relative.toString().replace('\\', '/');
        if (rel.startsWith("src/main/resources/static/")) {
            return false;
        }
        String name = relative.getFileName().toString().toLowerCase(Locale.ROOT);
        if (IDENTITY_FILES.contains(name) || SKIP_FILES.contains(name)) {
            return false;
        }
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1);
        return TEXT_EXT.contains(ext) || name.equals("dockerfile");
    }

    public void writePackage(Run run, Benchmark benchmark, Collection collection, Validation validation, OutputStream out) {
        Path snapshot = Path.of(collection.snapshotDir());
        List<String> included = new ArrayList<>();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Path rel : Files2.listFiles(snapshot)) {
                Path file = snapshot.resolve(rel);
                if (includeInPackage(rel) && Files.size(file) <= MAX_FILE_BYTES) {
                    String name = rel.toString().replace('\\', '/');
                    put(zip, "source/" + name, Files.readAllBytes(file));
                    included.add(name);
                }
            }
            put(zip, "TASK.md", benchmark.prompt().getBytes());
            Map<String, Object> verification = new LinkedHashMap<>();
            if (validation != null && validation.resultJson() != null) {
                Map<String, Object> result = Json.map(validation.resultJson());
                result.remove("toolchainImage");
                verification.put("status", validation.status());
                verification.put("result", result);
            } else {
                verification.put("status", "NOT_VALIDATED");
                verification.put("note", "공통 검증 결과가 없습니다. 객관적 검증 결과 없이 코드만 평가하세요.");
            }
            put(zip, "verification.json", Json.pretty(verification).getBytes());
            put(zip, "REVIEW_INSTRUCTIONS.md", instructions(run, benchmark, included.size()).getBytes());
            put(zip, "response-template.json", Json.pretty(template(run, collection)).getBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    public static String instructions(Run run, Benchmark benchmark, int files) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 독립 엔지니어링 품질 리뷰 요청\n\n");
        sb.append("제출물 ID: `").append(run.blindId()).append("`\n과제: ").append(benchmark.title()).append(" (버전 ")
                .append(benchmark.version()).append(")\n\n");
        sb.append("""
                당신은 독립 리뷰어입니다. 이 패키지는 AI 코딩 에이전트가 공통 과제(TASK.md)를 수행한 결과물입니다. \
                제출한 에이전트·모델·워크플로우 정보는 의도적으로 제거되었습니다. 추측하지 말고 코드만 평가하세요.

                ## 자료
                - `TASK.md`: 모든 제출물에 동일하게 주어진 과제 요구사항
                - `source/`: 제출 소스 코드(빌드 산출물·의존성·에이전트 지침 파일 제외)
                - `verification.json`: Metricfolio 공통 검증 결과(빌드·에이전트 테스트·커버리지·공통 테스트). 기능 정확성은 여기서 이미 \
                객관적으로 측정되었으므로 점수에 다시 반영하지 말고 코드 품질 판단의 참고로만 사용하세요.

                ## 평가 항목 (각 1~5점)
                척도: 1 매우 부족, 2 부족, 3 보통, 4 우수, 5 매우 우수.

                """);
        for (ReviewContract.Criterion c : ReviewContract.CRITERIA) {
            sb.append("### ").append(c.title()).append(" (`").append(c.key()).append("`)\n").append(c.question()).append("\n\n");
            c.anchors().forEach((score, text) -> sb.append("- ").append(score).append("점: ").append(text).append('\n'));
            sb.append('\n');
        }
        sb.append("과제 특성(평가 중점): ").append(String.join(", ", benchmark.evaluationFocus())).append("\n\n");
        sb.append("""
                ## 응답 형식
                `response-template.json`과 같은 구조의 **JSON 하나만** 응답하세요. 규칙:
                - `schema`는 `metricfolio.review.v1`, `submissionId`와 `snapshotId`는 response-template.json의 값 그대로.
                - `reviewer.model`·`reviewer.reasoningEffort`에 평가에 사용한 모델과 추론 강도를 적으세요.
                - 다섯 항목 모두 `score`(1~5 정수), `rationale`(판단 기준을 포함한 근거), `evidence`(1개 이상, `path`는 source/ 아래 \
                상대 경로, `lines`는 줄 범위 예: "12-40", `note`는 설명)를 포함해야 합니다.
                - 점수를 합산하거나 종합 점수를 만들지 마세요.
                """);
        sb.append("\n포함 파일 수: ").append(files).append('\n');
        return sb.toString();
    }

    public static Map<String, Object> template(Run run, Collection collection) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("schema", ReviewContract.SCHEMA);
        t.put("submissionId", run.blindId());
        t.put("snapshotId", snapshotId(collection));
        t.put("reviewer", Map.of("model", "<모델 이름>", "reasoningEffort", "<추론 강도>"));
        Map<String, Object> scores = new LinkedHashMap<>();
        for (String key : ReviewContract.keys()) {
            scores.put(key, Map.of("score", 0, "rationale", "<판단 기준과 근거>",
                    "evidence", List.of(Map.of("path", "<source/ 아래 경로>", "lines", "<줄 범위>", "note", "<설명>"))));
        }
        t.put("scores", scores);
        t.put("summary", "<전체 요약(점수 합산 금지)>");
        return t;
    }

    /** 결과 JSON을 검증해 저장한다. 오류 목록이 비어 있으면 유효한 평가다. */
    static String snapshotId(Collection collection) {
        return "C" + collection.id();
    }

    public List<String> importReview(Run run, String raw) {
        List<String> errors = new ArrayList<>();
        JsonNode j = null;
        try {
            j = Json.tree(extractJson(raw));
        } catch (RuntimeException e) {
            errors.add("JSON 형식 오류: " + e.getMessage().lines().findFirst().orElse(""));
        }
        Map<String, Object> scores = new LinkedHashMap<>();
        String model = null;
        String effort = null;
        Collection reviewed = null;
        if (j != null) {
            if (!ReviewContract.SCHEMA.equals(j.path("schema").asString(""))) {
                errors.add("schema가 " + ReviewContract.SCHEMA + "가 아님");
            }
            if (!run.blindId().equals(j.path("submissionId").asString(""))) {
                errors.add("submissionId가 이 실행(" + run.blindId() + ")과 다름");
            }
            // 리뷰는 패키지를 만든 수집본에 연결한다(패키지를 받은 뒤 재수집해도 새 수집본의 리뷰로 표시하지 않음).
            String snapshot = j.path("snapshotId").asString("");
            reviewed = store.collections(run.id()).stream().filter(c -> snapshotId(c).equals(snapshot)).findFirst().orElse(null);
            if (reviewed == null) {
                errors.add("snapshotId가 이 실행의 수집본과 일치하지 않음(평가 패키지의 response-template.json 값을 그대로 사용)");
            }
            model = text(j.path("reviewer").path("model"));
            effort = text(j.path("reviewer").path("reasoningEffort"));
            if (model == null || model.startsWith("<")) {
                errors.add("reviewer.model 누락");
            }
            for (String key : ReviewContract.keys()) {
                JsonNode s = j.path("scores").path(key);
                if (!s.isObject()) {
                    errors.add(key + " 항목 누락");
                    continue;
                }
                JsonNode score = s.path("score");
                if (!score.isIntegralNumber() || score.asInt() < 1 || score.asInt() > 5) {
                    errors.add(key + ".score는 1~5 정수여야 함");
                }
                String rationale = text(s.path("rationale"));
                if (rationale == null || rationale.startsWith("<")) {
                    errors.add(key + ".rationale 누락");
                }
                List<Map<String, Object>> evidence = new ArrayList<>();
                for (JsonNode e : s.path("evidence")) {
                    String path = text(e.path("path"));
                    if (path != null && !path.startsWith("<")) {
                        Map<String, Object> ev = new LinkedHashMap<>();
                        ev.put("path", path);
                        ev.put("lines", text(e.path("lines")));
                        ev.put("note", text(e.path("note")));
                        evidence.add(ev);
                    }
                }
                if (evidence.isEmpty()) {
                    errors.add(key + ".evidence에 코드 위치가 없음");
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("score", score.isIntegralNumber() ? score.asInt() : null);
                item.put("rationale", rationale);
                item.put("evidence", evidence);
                scores.put(key, item);
            }
            String summary = text(j.path("summary"));
            if (summary != null) {
                scores.put("_summary", summary);
            }
        }
        boolean valid = errors.isEmpty();
        // 패키지는 최신 수집본으로 만들므로 가져온 리뷰도 그 수집본에 연결한다.
        Long collectionId = reviewed == null ? null : reviewed.id();
        store.createReview(run.id(), collectionId, valid, valid ? null : String.join("\n", errors), raw, model, effort, valid ? Json.write(scores) : null);
        store.addEvent(run.id(), valid ? "REVIEW_IMPORTED" : "REVIEW_REJECTED", valid ? model : String.join("; ", errors));
        return errors;
    }

    /** 응답에 코드 블록 등이 섞여 있으면 첫 '{'부터 마지막 '}'까지를 사용한다. */
    static String extractJson(String raw) {
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end < start) {
            return raw;
        }
        return raw.substring(start, end + 1);
    }

    private static String text(JsonNode n) {
        if (n == null || !n.isString()) {
            return null;
        }
        String s = n.asString().trim();
        return s.isEmpty() ? null : s;
    }
}
