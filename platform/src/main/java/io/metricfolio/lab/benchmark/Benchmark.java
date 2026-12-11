package io.metricfolio.lab.benchmark;

import java.nio.file.Path;
import java.util.List;

/**
 * 공통 벤치마크 과제. benchmarks/&lt;id&gt;/ 디렉터리의 benchmark.json, PROMPT.md, starter/, validation/로 정의된다.
 *
 * @param supersedes 이 과제가 신규 실험의 기본 대상에서 대체하는 이전 과제 ID. 이전 과제의 정의·실행·결과는 그대로 보존한다.
 * @param hash 디렉터리 전체 내용 해시. 실행에 기록해 같은 과제 기준인지 대조한다.
 */
public record Benchmark(
        String id,
        String version,
        String title,
        String category,
        String summary,
        String toolchain,
        List<String> stack,
        List<Requirement> requirements,
        List<String> unverifiedNotes,
        List<String> evaluationFocus,
        List<String> userEvaluationHints,
        List<String> supersedes,
        int runtimePort,
        String prompt,
        String hash,
        Path dir) {

    public record Requirement(String id, String text, List<String> checks) {
    }

    public Path starterDir() {
        return dir.resolve("starter");
    }

    public Path validationDir() {
        return dir.resolve("validation");
    }

    public String shortHash() {
        return hash.substring(0, 12);
    }
}
