package io.metricfolio.lab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.metricfolio.lab.benchmark.BenchmarkCatalog;
import io.metricfolio.lab.review.ReviewContract;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.support.Json;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** 정상 진입점(HTTP)으로 실험 생성 → 독립 작업 공간 → 수집 → 리뷰 → 사용자 평가 → 비교 흐름을 검증한다. */
@SpringBootTest
@AutoConfigureMockMvc
class LabFlowTest {

    static final Path HOME;
    static final Path CLAUDE;

    static {
        try {
            HOME = Files.createTempDirectory("mf-home");
            CLAUDE = Files.createTempDirectory("mf-claude");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:mem:lab;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH");
        r.add("spring.datasource.username", () -> "sa");
        r.add("spring.datasource.password", () -> "");
        r.add("metricfolio.home", HOME::toString);
        r.add("metricfolio.benchmarks-dir", () -> "../benchmarks");
        r.add("metricfolio.claude-projects-dir", CLAUDE::toString);
        r.add("metricfolio.codex-sessions-dir", () -> "");
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    LabStore store;
    @Autowired
    BenchmarkCatalog catalog;
    @Autowired
    io.metricfolio.lab.web.RunViews views;

    @Test
    void fullUserFlow() throws Exception {
        assertThat(catalog.all()).extracting(b -> b.id()).containsExactly("traffic-sim", "tower-defense", "space-explorer");

        mvc.perform(post("/experiments").param("name", "E2E").param("benchmarks", "tower-defense", "traffic-sim")
                .param("groupLabel", "A", "B").param("groupAgent", "claude-code", "codex").param("groupModel", "claude-x", "gpt-x")
                .param("groupEffort", "high", "medium").param("groupWorkflow", "Hansam", "").param("groupWorkflowVersion", "2.0", "")
                .param("groupInstructions", "", "")).andExpect(status().is3xxRedirection());
        long experimentId = store.experiments().get(0).id();
        var groups = store.groups(experimentId);
        long groupA = groups.get(0).id();
        long groupB = groups.get(1).id();

        // 같은 과제의 두 비교군에 독립 작업 공간 준비, 반복 실행은 덮어쓰지 않음
        mvc.perform(post("/experiments/" + experimentId + "/runs").param("groupId", "" + groupA).param("benchmarkId", "tower-defense"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/experiments/" + experimentId + "/runs").param("groupId", "" + groupB).param("benchmarkId", "tower-defense"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/experiments/" + experimentId + "/runs").param("groupId", "" + groupA).param("benchmarkId", "tower-defense"))
                .andExpect(status().is3xxRedirection());
        List<Run> runs = store.runsForBenchmark("tower-defense");
        assertThat(runs).hasSize(3);
        Run a1 = runs.stream().filter(r -> r.groupId() == groupA && r.attempt() == 1).findFirst().orElseThrow();
        Run a2 = runs.stream().filter(r -> r.groupId() == groupA && r.attempt() == 2).findFirst().orElseThrow();
        Run b1 = runs.stream().filter(r -> r.groupId() == groupB).findFirst().orElseThrow();
        Path wsA = Path.of(a1.workspaceDir());
        Path wsB = Path.of(b1.workspaceDir());
        assertThat(wsA).isNotEqualTo(Path.of(a2.workspaceDir()));
        assertThat(Files.readString(wsA.resolve("TASK.md"))).isEqualTo(Files.readString(wsB.resolve("TASK.md")));
        assertThat(Files.readString(wsA.resolve("src/core/index.ts"))).isEqualTo(Files.readString(wsB.resolve("src/core/index.ts")));
        assertThat(wsA.resolve(".claude/settings.json")).exists();
        assertThat(wsB.resolve(".claude/settings.json")).doesNotExist();
        // 미준비 벤치마크는 거부
        mvc.perform(post("/experiments/" + experimentId + "/runs").param("groupId", "" + groupA).param("benchmarkId", "space-explorer"))
                .andExpect(status().isBadRequest());

        // 에이전트 결과물과 Claude Code 로그를 흉내낸다(작업 공간 경로와 cwd 일치)
        Files.writeString(wsA.resolve("src/core/game.ts"), "export const x = 1;\n");
        Files.writeString(wsA.resolve("CLAUDE.md"), "workflow identity\n");
        String cwd = wsA.toString();
        Path proj = Files.createDirectories(CLAUDE.resolve(cwd.replaceAll("[^A-Za-z0-9]", "-")));
        String esc = cwd.replace("\\", "\\\\");
        Files.writeString(proj.resolve("abc.jsonl"), String.join("\n",
                "{\"type\":\"user\",\"cwd\":\"" + esc + "\",\"sessionId\":\"abc\",\"timestamp\":\"2026-12-09T10:00:00Z\",\"message\":{\"role\":\"user\",\"content\":\"go\"}}",
                "{\"type\":\"assistant\",\"cwd\":\"" + esc + "\",\"timestamp\":\"2026-12-09T10:03:00Z\",\"message\":{\"id\":\"m\",\"content\":[{\"type\":\"tool_use\",\"name\":\"Skill\",\"input\":{\"skill\":\"hansam:implementation\"}}],\"usage\":{\"input_tokens\":3,\"output_tokens\":4}}}"));
        Files.setLastModifiedTime(proj.resolve("abc.jsonl"), java.nio.file.attribute.FileTime.from(java.time.Instant.now()));
        Files.writeString(wsA.resolve(".metricfolio/claude-usage.jsonl"),
                "{\"ts\":\"2026-12-09T10:00:30Z\",\"rateLimits\":{\"five_hour\":{\"used_percentage\":10,\"resets_at\":1800000000}}}\n"
                        + "{\"ts\":\"2026-12-09T10:03:00Z\",\"rateLimits\":{\"five_hour\":{\"used_percentage\":12,\"resets_at\":1800000000}}}\n");

        mvc.perform(get("/runs/" + a1.id()).param("detect", "true")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Claude Code 1개")));
        mvc.perform(post("/runs/" + a1.id() + "/submit")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/runs/" + b1.id() + "/submit")).andExpect(status().is3xxRedirection());

        Map<String, Object> mA = Json.map(store.latestCollection(a1.id()).orElseThrow().metricsJson());
        assertThat(((Map<String, Object>) mA.get("time")).get("agentWorkSeconds")).isEqualTo(180.0);
        assertThat(((Map<String, Object>) ((Map<String, Object>) mA.get("usage")).get("fiveHour")).get("deltaPp")).isEqualTo(2.0);
        assertThat(store.run(a1.id()).orElseThrow().status()).isEqualTo("COLLECTED");
        // 로그가 없는 실행은 수집 불완전·미수집으로 표시(0으로 채우지 않음)
        Map<String, Object> mB = Json.map(store.latestCollection(b1.id()).orElseThrow().metricsJson());
        assertThat(store.run(b1.id()).orElseThrow().status()).isEqualTo("COLLECTION_INCOMPLETE");
        assertThat(((Map<String, Object>) mB.get("time")).get("status")).isEqualTo("NOT_COLLECTED");
        assertThat(((Map<String, Object>) mB.get("time"))).doesNotContainKey("agentWorkSeconds");

        // 평가 패키지: 식별 파일 제외, 제출물 ID 포함
        byte[] zip = mvc.perform(get("/runs/" + a1.id() + "/review-package")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsByteArray();
        List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (var e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                names.add(e.getName());
            }
        }
        assertThat(names).contains("TASK.md", "REVIEW_INSTRUCTIONS.md", "verification.json", "source/src/core/game.ts")
                .noneMatch(n -> n.contains("CLAUDE.md") || n.contains(".claude/") || n.contains(".metricfolio"));

        // 잘못된 리뷰는 거부되어 평가로 쓰지 않음
        mvc.perform(post("/runs/" + a1.id() + "/reviews").param("json", "{\"schema\":\"x\"}")).andExpect(status().is3xxRedirection());
        assertThat(store.latestValidReview(a1.id())).isEmpty();
        Map<String, Object> review = new LinkedHashMap<>();
        review.put("schema", ReviewContract.SCHEMA);
        review.put("submissionId", a1.blindId());
        review.put("snapshotId", "C" + store.latestCollection(a1.id()).orElseThrow().id());
        review.put("reviewer", Map.of("model", "gpt-review", "reasoningEffort", "high"));
        Map<String, Object> scores = new LinkedHashMap<>();
        for (String k : ReviewContract.keys()) {
            scores.put(k, Map.of("score", 4, "rationale", "근거", "evidence", List.of(Map.of("path", "src/core/game.ts", "lines", "1"))));
        }
        review.put("scores", scores);
        Map<String, Object> stale = new LinkedHashMap<>(review);
        stale.put("snapshotId", "C999999");
        mvc.perform(post("/runs/" + a1.id() + "/reviews").param("json", Json.write(stale))).andExpect(status().is3xxRedirection());
        assertThat(store.latestValidReview(a1.id())).isEmpty();
        mvc.perform(multipart("/runs/" + a1.id() + "/reviews").file("file", Json.write(review).getBytes())).andExpect(status().is3xxRedirection());
        assertThat(store.latestValidReview(a1.id())).isPresent();

        mvc.perform(post("/runs/" + a1.id() + "/evaluations").param("visual", "4").param("usability", "3").param("interaction", "5")
                .param("stability", "4").param("satisfaction", "4").param("comment", "좋음")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/runs/" + a1.id() + "/evaluations").param("visual", "9").param("usability", "3").param("interaction", "5")
                .param("stability", "4").param("satisfaction", "4")).andExpect(status().isBadRequest());

        // 화면 렌더링: 실행·비교·대시보드·벤치마크·소스
        mvc.perform(get("/runs/" + a1.id())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("hansam:implementation")));
        mvc.perform(get("/compare").param("benchmark", "tower-defense").param("left", "" + a1.id()).param("right", "" + b1.id()))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("미수집")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("gpt-review")));
        mvc.perform(get("/compare").param("benchmark", "traffic-sim").param("left", "" + a1.id()).param("right", "" + b1.id()))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("같은 과제의 실행만")));
        mvc.perform(get("/")).andExpect(status().isOk());
        mvc.perform(get("/experiments/" + experimentId)).andExpect(status().isOk());
        mvc.perform(get("/benchmarks/traffic-sim")).andExpect(status().isOk());
        mvc.perform(get("/experiments/new")).andExpect(status().isOk());
        mvc.perform(get("/experiments")).andExpect(status().isOk());
        mvc.perform(get("/runs/" + a1.id() + "/source").param("path", "src/core/game.ts")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("export const x")));
        mvc.perform(get("/runs/" + a1.id() + "/source").param("path", "../../../etc/passwd")).andExpect(status().isBadRequest());
        mvc.perform(get("/runs/999999")).andExpect(status().isNotFound());

        // 검증 결과는 검증한 수집본에만 연결: 재수집하면 다시 검증할 때까지 미검증
        long firstCollection = store.latestCollection(a1.id()).orElseThrow().id();
        long v = store.createValidation(a1.id(), firstCollection);
        store.finishValidation(v, "COMPLETED", "{\"steps\":[],\"commonChecks\":[]}", "");
        assertThat(views.view(a1.id()).validation()).isNotNull();
        mvc.perform(post("/runs/" + a1.id() + "/collect")).andExpect(status().is3xxRedirection());
        assertThat(store.latestCollection(a1.id()).orElseThrow().id()).isNotEqualTo(firstCollection);
        assertThat(views.view(a1.id()).validation()).isNull();
        // 독립 리뷰도 평가한 수집본에만 연결: 재수집 후에는 미평가(이력은 보존)
        assertThat(views.view(a1.id()).review()).isNull();
        assertThat(views.view(a1.id()).reviews()).isNotEmpty();

        // 로컬 전용: 루프백이 아닌 Host(DNS 리바인딩·내부 네트워크 호출)와 다른 출처의 상태 변경 요청은 거부
        mvc.perform(get("/").with(r -> { r.setServerName("app"); return r; })).andExpect(status().isForbidden());
        mvc.perform(post("/runs/" + a1.id() + "/validate").header("Host", "localhost:18080").header("Origin", "http://localhost:18100"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/runs/" + a1.id() + "/evaluations").header("Host", "localhost:18080").header("Origin", "http://localhost:18080")
                .param("visual", "4").param("usability", "3").param("interaction", "5").param("stability", "4").param("satisfaction", "4"))
                .andExpect(status().is3xxRedirection());
    }
}
