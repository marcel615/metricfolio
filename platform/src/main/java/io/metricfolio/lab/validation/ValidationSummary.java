package io.metricfolio.lab.validation;

import io.metricfolio.lab.benchmark.Benchmark;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 공통 검증 결과에서 요구사항 충족률과 공통 테스트 통과율을 계산한다. 분자·분모와 근거를 보존하며
 * 실행되지 않은 검증과 자동 검증 항목이 없는 요구사항은 통과로 처리하지 않는다(미검증).
 */
public final class ValidationSummary {

    private ValidationSummary() {
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> compute(Benchmark benchmark, Map<String, Object> result) {
        List<Map<String, Object>> checks = (List<Map<String, Object>>) result.getOrDefault("commonChecks", List.of());
        Map<String, String> statusById = new LinkedHashMap<>();
        checks.forEach(c -> statusById.put(String.valueOf(c.get("id")), String.valueOf(c.get("status"))));
        long passed = statusById.values().stream().filter("PASSED"::equals).count();
        long failed = statusById.values().stream().filter("FAILED"::equals).count();
        long notRun = statusById.size() - passed - failed;

        List<Map<String, Object>> requirements = new ArrayList<>();
        int met = 0;
        int notMet = 0;
        int unverified = 0;
        for (Benchmark.Requirement r : benchmark.requirements()) {
            String status;
            if (r.checks().isEmpty()) {
                status = "UNVERIFIED";
            } else if (r.checks().stream().anyMatch(c -> "FAILED".equals(statusById.get(c)))) {
                status = "NOT_MET";
            } else if (r.checks().stream().allMatch(c -> "PASSED".equals(statusById.get(c)))) {
                status = "MET";
            } else {
                status = "UNVERIFIED";
            }
            switch (status) {
                case "MET" -> met++;
                case "NOT_MET" -> notMet++;
                default -> unverified++;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", r.id());
            row.put("text", r.text());
            row.put("checks", r.checks());
            row.put("status", status);
            requirements.add(row);
        }

        List<Map<String, Object>> steps = (List<Map<String, Object>>) result.getOrDefault("steps", List.of());
        boolean buildOk = !steps.isEmpty() && steps.stream().filter(s -> "build".equals(s.get("kind")))
                .allMatch(s -> "PASSED".equals(s.get("status")) || "SKIPPED".equals(s.get("status")));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("commonChecks", Map.of("passed", passed, "failed", failed, "notRun", notRun, "total", statusById.size()));
        summary.put("commonPassRate", statusById.isEmpty() ? null : Math.round(passed * 1000.0 / statusById.size()) / 10.0);
        summary.put("requirements", requirements);
        summary.put("requirementsMet", met);
        summary.put("requirementsNotMet", notMet);
        summary.put("requirementsUnverified", unverified);
        summary.put("requirementsTotal", benchmark.requirements().size());
        summary.put("requirementRate", Math.round(met * 1000.0 / Math.max(1, benchmark.requirements().size())) / 10.0);
        summary.put("buildSucceeded", buildOk);
        return summary;
    }
}
