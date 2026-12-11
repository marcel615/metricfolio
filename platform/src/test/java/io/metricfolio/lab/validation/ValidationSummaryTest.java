package io.metricfolio.lab.validation;

import static org.assertj.core.api.Assertions.assertThat;

import io.metricfolio.lab.benchmark.Benchmark;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ValidationSummaryTest {

    @Test
    void notRunAndUncheckedRequirementsAreUnverifiedNotPassed() {
        Benchmark b = new Benchmark("x", "1", "X", "", "", "node", List.of(),
                List.of(new Benchmark.Requirement("R1", "a", List.of("c1", "c2")), new Benchmark.Requirement("R2", "b", List.of("c3")),
                        new Benchmark.Requirement("R3", "c", List.of("c4")), new Benchmark.Requirement("R4", "d", List.of())),
                List.of(), List.of(), List.of(), List.of(), 8080, "", "h".repeat(64), Path.of("."));
        Map<String, Object> result = Map.of(
                "commonChecks", List.of(Map.of("id", "c1", "status", "PASSED"), Map.of("id", "c2", "status", "PASSED"),
                        Map.of("id", "c3", "status", "FAILED"), Map.of("id", "c4", "status", "NOT_RUN")),
                "steps", List.of(Map.of("kind", "build", "status", "PASSED")));
        Map<String, Object> s = ValidationSummary.compute(b, result);
        assertThat(s.get("requirementsMet")).isEqualTo(1);
        assertThat(s.get("requirementsNotMet")).isEqualTo(1);
        assertThat(s.get("requirementsUnverified")).isEqualTo(2);
        assertThat(s.get("requirementRate")).isEqualTo(25.0);
        assertThat(s.get("commonPassRate")).isEqualTo(50.0);
        assertThat((Map<String, Object>) s.get("commonChecks")).containsEntry("notRun", 1L);
        assertThat(s.get("buildSucceeded")).isEqualTo(true);
    }
}
