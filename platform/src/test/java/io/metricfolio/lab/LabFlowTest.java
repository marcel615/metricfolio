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
import java.time.Instant;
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
    static final Path CODEX;

    static {
        try {
            HOME = Files.createTempDirectory("mf-home");
            CLAUDE = Files.createTempDirectory("mf-claude");
            CODEX = Files.createTempDirectory("mf-codex");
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
        r.add("metricfolio.codex-sessions-dir", CODEX::toString);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    LabStore store;
    @Autowired
    org.springframework.jdbc.core.simple.JdbcClient jdbc;
    @Autowired
    BenchmarkCatalog catalog;
    @Autowired
    io.metricfolio.lab.web.RunViews views;

    @Test
    void fullUserFlow() throws Exception {
        assertThat(catalog.all()).extracting(b -> b.id()).containsExactly("interior-planner", "tower-defense-v2", "space-explorer-v2",
                "traffic-sim", "tower-defense", "space-explorer");
        assertThat(catalog.active()).extracting(b -> b.id()).containsExactly("interior-planner", "tower-defense-v2", "space-explorer-v2");

        // 신규 실험은 하나의 실행 조건을 가지며 모든 벤치마크를 포함한다. 두 번째 조건은 기존 복수 비교군 실험을 흉내 내 직접 추가한다.
        mvc.perform(post("/experiments").param("name", "E2E").param("agent", "claude-code").param("model", "claude-x")
                .param("effort", "high")).andExpect(status().is3xxRedirection());
        long experimentId = store.experiments().get(0).id();
        // 신규 실험의 기본 과제는 최신 세 과제이며 이전 버전은 제외한다.
        assertThat(store.experimentBenchmarks(experimentId)).containsExactlyInAnyOrder("interior-planner", "tower-defense-v2", "space-explorer-v2");
        assertThat(store.groups(experimentId)).hasSize(1);
        // 이전 버전 과제는 기존 실험처럼 연결되어 있을 때 계속 실행·조회할 수 있다(기존 실험을 흉내 낸다).
        store.addExperimentBenchmark(experimentId, "tower-defense");
        store.createGroup(experimentId, "B", "codex", "gpt-x", "medium", null, null, null);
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
        List<Run> runs = store.runs(experimentId);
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
        // 실험에 속하지 않은 벤치마크는 거부
        mvc.perform(post("/experiments/" + experimentId + "/runs").param("groupId", "" + groupA).param("benchmarkId", "unknown-benchmark"))
                .andExpect(status().isBadRequest());

        useLegacyCollection(a1);
        // 기존 실행의 작업 공간 경로와 cwd가 일치하는 Claude Code 로그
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
        // 과정 분석(Skill·도구 호출·위임 집계)은 화면에 표시하지 않는다. 수집한 원본 측정값은 보존한다(아래 metrics 검증).
        mvc.perform(get("/runs/" + a1.id())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("hansam:implementation"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("과정 분석"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("도구 호출"))));
        mvc.perform(get("/compare").param("benchmark", "tower-defense").param("left", "" + a1.id()).param("right", "" + b1.id()))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("미수집")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("gpt-review")))
                // 좌우 대응 영역은 같은 행에 배치한다. 과정 분석은 표시하지 않는다.
                .andExpect(content().string(org.hamcrest.Matchers.containsString("pair-cell")))
                // 행마다 왼쪽·오른쪽 셀이 짝을 이룬다(한쪽만 있으면 그리드 열이 어긋난다).
                .andExpect(result -> {
                    String html = result.getResponse().getContentAsString();
                    assertThat(java.util.regex.Pattern.compile("pair-cell[^\"]*side-left").matcher(html).results().count())
                            .isEqualTo(java.util.regex.Pattern.compile("pair-cell[^\"]*side-right").matcher(html).results().count());
                })
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("과정 분석"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("도구 호출"))));
        // 과제를 바꿔도 선택한 실험·회차는 유지하고, 대응 실행이 없으면 다른 실행을 고르지 않고 없음으로 표시한다.
        mvc.perform(get("/compare").param("benchmark", "traffic-sim").param("left", "" + a1.id()).param("right", "" + b1.id()))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("이 과제의 실행 없음")));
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

    @Test
    void externalSessionsStaySeparateAcrossRunsAndRecollection() throws Exception {
        long experimentId = store.createExperiment("External sessions", "");
        store.addExperimentBenchmark(experimentId, "tower-defense");
        long codex = store.createGroup(experimentId, "Codex", "codex", "test", "", "", "", "");
        long claude = store.createGroup(experimentId, "Claude", "claude-code", "test", "", "", "", "");
        for (long group : List.of(codex, codex, claude)) {
            mvc.perform(post("/experiments/" + experimentId + "/runs")
                    .param("groupId", Long.toString(group)).param("benchmarkId", "tower-defense")).andExpect(status().is3xxRedirection());
        }
        List<Run> runs = store.runs(experimentId);
        Run first = runs.get(0);
        Run second = runs.get(1);
        Run third = runs.get(2);
        useLegacyCollection(first);
        useLegacyCollection(second);
        useLegacyCollection(third);
        String cwd = "/external/shared";
        String main = "11111111-1111-4111-8111-111111111111";
        String other = "22222222-2222-4222-8222-222222222222";
        String child = "33333333-3333-4333-8333-333333333333";
        String claudeId = "44444444-4444-4444-8444-444444444444";
        Instant start = Instant.now().plusSeconds(1);
        codexLog(main, cwd, start, null, 3);
        codexLog(other, cwd, start, null, 90);
        codexLog(child, "/child/worktree", start, main, 7);
        String delegation = Json.write(Map.of("type", "response_item", "payload",
                Map.of("type", "function_call", "name", "spawn_agent", "call_id", "same-delegation"))) + "\n";
        for (String session : List.of(main, child)) {
            Files.writeString(CODEX.resolve(session + ".jsonl"), delegation, java.nio.file.StandardOpenOption.APPEND);
        }

        linkExternalSession(first, cwd, "");
        mvc.perform(get("/runs/" + first.id()).param("detect", "true")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("메인 세션 ID를 저장하세요.")));
        linkExternalSession(first, cwd, main);
        mvc.perform(post("/runs/" + second.id() + "/agent-session").param("cwd", cwd).param("sessionId", main))
                .andExpect(status().isBadRequest());
        linkExternalSession(second, cwd, other);
        mvc.perform(get("/runs/" + first.id()).param("detect", "true")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Codex 2개")));
        mvc.perform(post("/runs/" + first.id() + "/submit")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/runs/" + second.id() + "/submit")).andExpect(status().is3xxRedirection());
        assertThat(latestMetrics(first).path("tokens").path("input").asLong()).isEqualTo(10);
        assertThat(latestMetrics(first).path("process").path("delegations").asInt()).isEqualTo(1);
        assertThat(latestMetrics(first).path("process").path("tools").has("copied_call")).isFalse();
        assertThat(latestMetrics(first).path("sessions").path(1).path("sessionId").asString()).isEqualTo(child);
        assertThat(latestMetrics(first).path("sessions").path(1).path("kind").asString()).isEqualTo("subagent");
        assertThat(latestMetrics(first).path("time").path("agentWorkSeconds").asDouble()).isEqualTo(5);
        assertThat(latestMetrics(second).path("tokens").path("input").asLong()).isEqualTo(90);

        var collected = store.latestCollection(first.id()).orElseThrow();
        linkExternalSession(first, "", "");
        mvc.perform(post("/runs/" + second.id() + "/agent-session").param("cwd", cwd).param("sessionId", main))
                .andExpect(status().isBadRequest());
        linkExternalSession(first, cwd, main);
        Files.copy(CODEX.resolve(main + ".jsonl"), CODEX.resolve("duplicate-" + main + ".jsonl"));
        mvc.perform(get("/runs/" + first.id()).param("detect", "true")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("같은 메인 세션 ID의 로그가 여러 개")));
        mvc.perform(post("/runs/" + first.id() + "/collect")).andExpect(status().is3xxRedirection());
        assertThat(store.latestCollection(first.id()).orElseThrow().status()).isEqualTo("INCOMPLETE");
        assertThat(store.collection(collected.id()).orElseThrow()).isEqualTo(collected);

        Path project = Files.createDirectories(CLAUDE.resolve("-external-shared"));
        var agentCall = Map.of("type", "tool_use", "name", "Agent", "id", "same-agent-call");
        String claudeMain = claudeRow("user", claudeId, cwd, start, Map.of("content", "test")) + "\n"
                + claudeRow("assistant", claudeId, cwd, start.plusSeconds(5),
                        Map.of("id", "message-main", "stop_reason", "end_turn", "usage", Map.of("input_tokens", 4),
                                "content", List.of(agentCall)));
        Files.writeString(project.resolve(claudeId + ".jsonl"), claudeMain);
        Path children = Files.createDirectories(project.resolve(claudeId).resolve("subagents"));
        Files.writeString(children.resolve("agent-valid.jsonl"), claudeRow("assistant", claudeId, cwd, start.plusSeconds(2),
                Map.of("id", "message-child", "usage", Map.of("input_tokens", 6), "content", List.of(agentCall))));
        Files.writeString(children.resolve("agent-unrelated.jsonl"), claudeRow("assistant", other, cwd, start.plusSeconds(3),
                Map.of("id", "message-unrelated", "usage", Map.of("input_tokens", 100))));
        Path usage = Path.of(third.workspaceDir()).resolve(".metricfolio/claude-usage.jsonl");
        Files.writeString(usage, statusSample(claudeId, start, 10) + "\n" + statusSample(other, start.plusSeconds(1), 99) + "\n"
                + statusSample(claudeId, start.plusSeconds(5), 12) + "\n");
        linkExternalSession(third, cwd, claudeId);
        mvc.perform(get("/runs/" + third.id()).param("detect", "true")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Claude Code 2개")));
        mvc.perform(post("/runs/" + third.id() + "/submit")).andExpect(status().is3xxRedirection());
        var metrics = latestMetrics(third);
        assertThat(metrics.path("tokens").path("input").asLong()).isEqualTo(10);
        assertThat(metrics.path("process").path("delegations").asInt()).isEqualTo(1);
        assertThat(metrics.path("usage").path("fiveHour").path("deltaPp").asDouble()).isEqualTo(2);
        var collection = store.latestCollection(third.id()).orElseThrow();
        assertThat(Path.of(collection.snapshotDir()).resolve(".metricfolio/claude-usage.jsonl")).doesNotExist();
        assertThat(Files.readString(Path.of(collection.snapshotDir()).getParent().resolve("logs/claude-statusline/claude-usage.jsonl")))
                .doesNotContain(other);
        linkExternalSession(third, "", "");
        mvc.perform(post("/runs/" + third.id() + "/collect")).andExpect(status().is3xxRedirection());
        assertThat(latestMetrics(third).path("usage").path("samples").asInt()).isZero();
    }

    @Test
    void collectsIndependentCliDelegationByProviderWithoutDoubleCounting() throws Exception {
        long experiment = store.createExperiment("Independent CLI delegation", "");
        store.addExperimentBenchmark(experiment, "tower-defense");
        long group = store.createGroup(experiment, "Main", "codex", "test", "", "", "", "");
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/experiments/" + experiment + "/runs")
                    .param("groupId", Long.toString(group)).param("benchmarkId", "tower-defense")).andExpect(status().is3xxRedirection());
        }
        List<Run> runs = store.runs(experiment);
        Run main = runs.get(0);
        Run second = runs.get(1);
        useLegacyCollection(main);
        useLegacyCollection(second);
        String cwd = main.workspaceDir();
        String external = "/independent/claude";
        String mainId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
        String codexId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
        String claudeId = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
        String unrelatedId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
        Instant start = Instant.now().plusSeconds(1);
        codexLog(mainId, cwd, start, null, 3);
        codexLog(codexId, cwd, start, null, 7);
        Path project = Files.createDirectories(CLAUDE.resolve("-independent-claude"));
        for (String id : List.of(claudeId, unrelatedId)) {
            Files.writeString(project.resolve(id + ".jsonl"), claudeRow("user", id, external, start, Map.of("content", "test")) + "\n"
                    + claudeRow("assistant", id, external, start.plusSeconds(5),
                            Map.of("id", "msg-" + id, "stop_reason", "end_turn", "usage", Map.of("input_tokens", 5))));
        }
        Path measure = Path.of(cwd).resolve(".metricfolio");
        assertThat(measure.resolve("claude-settings.json")).exists();
        Files.delete(measure.resolve("claude-settings.json"));
        mvc.perform(post("/runs/" + main.id() + "/delegation-settings")).andExpect(status().is3xxRedirection());
        assertThat(measure.resolve("claude-settings.json")).exists();
        String sameProvider = delegationLine("codex", cwd, codexId);
        String otherProvider = delegationLine("claude-code", external, claudeId);
        Files.writeString(measure.resolve("delegated-sessions.jsonl"), sameProvider + otherProvider + sameProvider);
        Files.writeString(measure.resolve("claude-usage.jsonl"), statusSample(claudeId, start, 10) + "\n"
                + statusSample(unrelatedId, start.plusSeconds(2), 100) + "\n" + statusSample(claudeId, start.plusSeconds(5), 12));
        Path otherManifest = Path.of(second.workspaceDir()).resolve(".metricfolio/delegated-sessions.jsonl");
        Files.writeString(otherManifest, delegationLine("codex", cwd, mainId));
        mvc.perform(get("/runs/" + second.id()).param("detect", "true")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("다른 실행의 결과물 작업 공간")));
        mvc.perform(post("/runs/" + second.id() + "/submit")).andExpect(status().is3xxRedirection());
        assertThat(latestMetrics(second).path("delegatedSessions").path(0).path("status").asString()).isEqualTo("NOT_COLLECTED");
        mvc.perform(get("/runs/" + main.id()).param("detect", "true")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("독립 위임 2건")));
        mvc.perform(post("/runs/" + main.id() + "/submit")).andExpect(status().is3xxRedirection());
        var metrics = latestMetrics(main);
        assertThat(metrics.path("tokens").path("input").asInt()).isEqualTo(3);
        assertThat(metrics.path("providerTokens").path("openai").path("input").asInt()).isEqualTo(10);
        assertThat(metrics.path("providerTokens").path("anthropic").path("input").asInt()).isEqualTo(5);
        assertThat(metrics.path("delegatedSessions").size()).isEqualTo(2);
        assertThat(metrics.path("delegatedSessions").path(1).path("metrics").path("usage").path("fiveHour").path("deltaPp").asDouble())
                .isEqualTo(2);
        assertThat(store.latestCollection(main.id()).orElseThrow().sourcesJson()).doesNotContain(unrelatedId);
        mvc.perform(get("/runs/" + main.id())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("공급자별 토큰 사용량")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Anthropic · Claude Code")));
        mvc.perform(get("/compare").param("benchmark", "tower-defense").param("left", "" + main.id()).param("right", "" + second.id()))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("공급자별 토큰 사용량")));
        mvc.perform(post("/runs/" + second.id() + "/agent-session").param("cwd", cwd).param("sessionId", mainId))
                .andExpect(status().isBadRequest());
        Files.writeString(otherManifest, otherProvider);
        mvc.perform(post("/runs/" + second.id() + "/collect")).andExpect(status().is3xxRedirection());
        assertThat(latestMetrics(second).path("delegatedSessions").path(0).path("status").asString()).isEqualTo("NOT_COLLECTED");
        assertThat(store.latestCollection(second.id()).orElseThrow().status()).isEqualTo("INCOMPLETE");
    }

    @Test
    void automaticallyCollectsRelatedSessionsAndKeepsTheFirstCaptureWindow() throws Exception {
        long experiment = store.createExperiment("Automatic session collection", "");
        store.addExperimentBenchmark(experiment, "tower-defense");
        long group = store.createGroup(experiment, "Codex", "codex", "test", "", "", "", "");
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/experiments/" + experiment + "/runs")
                    .param("groupId", Long.toString(group)).param("benchmarkId", "tower-defense"))
                    .andExpect(status().is3xxRedirection());
        }
        List<Run> runs = store.runs(experiment);
        Run first = runs.get(0);
        Run second = runs.get(1);
        String cwd = "C:/shared/experiment";
        String main = "a1000000-0000-4000-8000-000000000001";
        String nativeChild = "a1000000-0000-4000-8000-000000000002";
        String codexDelegate = "a1000000-0000-4000-8000-000000000003";
        String claudeDelegate = "a1000000-0000-4000-8000-000000000004";
        String repeated = "a1000000-0000-4000-8000-000000000005";
        String unrelated = "a1000000-0000-4000-8000-000000000006";
        Instant time = second.createdAt();
        codexLog(main, cwd, time, null, 3);
        codexLog(nativeChild, cwd, time, main, 2);
        codexLog(codexDelegate, cwd, time, null, 7);
        codexLog(repeated, cwd, time, null, 13);
        codexLog(unrelated, cwd, time, null, 99);
        appendCodexPrompt(repeated, time, "[Metricfolio run " + second.sessionMarker() + "]\\\n과제");
        appendCodexPrompt(unrelated, time, "Unrelated first request");
        appendCodexPrompt(unrelated, time, "[Metricfolio run " + first.sessionMarker() + "]\\\n과제");
        Path project = Files.createDirectories(CLAUDE.resolve("C--shared-experiment"));
        Files.writeString(project.resolve(claudeDelegate + ".jsonl"),
                claudeRow("user", claudeDelegate, cwd, time, Map.of("content", "delegate")) + "\n"
                + claudeRow("assistant", claudeDelegate, cwd, time,
                        Map.of("id", "delegated", "stop_reason", "end_turn", "usage", Map.of("input_tokens", 11))) + "\n");
        hook("codex", main, cwd, time, "start", null, "10:300", null);
        hook("codex", main, cwd, time.plusNanos(1), "prompt", first.sessionMarker(), "10:300", null);
        hook("codex", codexDelegate, cwd, time.plusNanos(2), "start", null, "20:400", "10:300");
        hook("claude-code", claudeDelegate, cwd, time.plusNanos(3), "start", null, "30:500", "20:400");
        hook("codex", unrelated, cwd, time, "start", null, "40:300", "10:200");
        hook("codex", unrelated, cwd, time.plusNanos(1), "prompt", null, "40:300", "10:200");
        hook("codex", unrelated, cwd, time.plusNanos(2), "prompt", first.sessionMarker(), "40:300", "10:200");
        hook("codex", repeated, cwd, time, "start", null, "50:300", null);
        hook("codex", repeated, cwd, time.plusNanos(1), "prompt", null, "50:300", null);

        mvc.perform(get("/runs/" + first.id()).param("detect", "true")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(first.sessionMarker())))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("독립 위임 2건")));
        mvc.perform(post("/runs/" + first.id() + "/submit")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/runs/" + second.id() + "/submit")).andExpect(status().is3xxRedirection());
        var metrics = latestMetrics(first);
        assertThat(metrics.path("linkedAgentSessionId").asString()).isEqualTo(main);
        assertThat(metrics.path("providerTokens").path("openai").path("input").asInt()).isEqualTo(12);
        assertThat(metrics.path("providerTokens").path("anthropic").path("input").asInt()).isEqualTo(11);
        assertThat(latestMetrics(second).path("tokens").path("input").asInt()).isEqualTo(13);
        var firstCollection = store.latestCollection(first.id()).orElseThrow();
        assertThat(firstCollection.status()).isEqualTo("COLLECTED");
        assertThat(firstCollection.sourcesJson()).doesNotContain(unrelated, repeated);
        Instant cutoff = store.run(first.id()).orElseThrow().sessionCutoff();

        Files.writeString(CODEX.resolve(main + ".jsonl"), Json.write(Map.of("type", "event_msg",
                "timestamp", cutoff.plusNanos(1000).toString(), "payload", Map.of("type", "token_count",
                        "info", Map.of("total_token_usage", Map.of("input_tokens", 250))))) + "\n",
                java.nio.file.StandardOpenOption.APPEND);
        mvc.perform(post("/runs/" + first.id() + "/collect")).andExpect(status().is3xxRedirection());
        assertThat(latestMetrics(first).path("providerTokens").path("openai").path("input").asInt()).isEqualTo(12);
        assertThat(latestMetrics(first).path("delegatedSessions").size()).isEqualTo(2);
        assertThat(store.run(first.id()).orElseThrow().sessionCutoff()).isEqualTo(cutoff);
        assertThat(Files.readString(Path.of(store.latestCollection(first.id()).orElseThrow().snapshotDir())
                .getParent().resolve("logs/codex/" + main + ".jsonl"))).doesNotContain("250");
    }

    private static void hook(String agent, String id, String cwd, Instant at, String kind, String marker, String process,
            String parent) throws Exception {
        var event = new LinkedHashMap<String, Object>();
        event.put("agent", agent);
        event.put("sessionId", id);
        event.put("cwd", cwd);
        event.put("at", at.toString());
        event.put("kind", kind);
        event.put("marker", marker);
        event.put("process", process);
        event.put("parent", parent);
        Path directory = Files.createDirectories(HOME.resolve(".session-events"));
        Files.writeString(directory.resolve(java.util.UUID.randomUUID() + ".json"), Json.write(event));
    }

    private void useLegacyCollection(Run run) {
        jdbc.sql("update run set session_marker = null where id = ?").param(run.id()).update();
    }

    private static String delegationLine(String agent, String cwd, String sessionId) {
        return Json.write(Map.of("agent", agent, "cwd", cwd, "sessionId", sessionId)) + "\n";
    }

    private void linkExternalSession(Run run, String cwd, String sessionId) throws Exception {
        mvc.perform(post("/runs/" + run.id() + "/agent-session").param("cwd", cwd).param("sessionId", sessionId))
                .andExpect(status().is3xxRedirection());
    }

    private tools.jackson.databind.JsonNode latestMetrics(Run run) {
        return Json.tree(store.latestCollection(run.id()).orElseThrow().metricsJson());
    }

    private static void codexLog(String id, String cwd, Instant startedAt, String parent, int input) throws Exception {
        Map<String, Object> meta = new LinkedHashMap<>(Map.of("id", id, "cwd", cwd, "timestamp", startedAt.toString()));
        String inherited = "";
        if (parent != null) {
            meta.put("thread_source", "subagent");
            meta.put("parent_thread_id", parent);
            meta.put("subagent_history_start_ordinal", 3);
            inherited = Json.write(Map.of("ordinal", 1, "type", "session_meta", "payload", Map.of("id", parent, "thread_source", "user")))
                    + "\n" + Json.write(Map.of("ordinal", 2, "type", "response_item", "payload",
                            Map.of("type", "function_call", "name", "copied_call"))) + "\n";
        }
        Map<String, Object> count = Map.of("type", "token_count", "info", Map.of("total_token_usage", Map.of("input_tokens", input)));
        Map<String, Object> attribution = Map.of("turn_trigger", "exec");
        String start = Json.write(Map.of("type", "event_msg", "timestamp", startedAt.toString(), "payload",
                Map.of("type", "task_started", "turn_id", id, "turn_attribution", attribution)));
        String end = Json.write(Map.of("type", "event_msg", "timestamp", startedAt.plusSeconds(5).toString(), "payload",
                Map.of("type", "task_complete", "turn_id", id)));
        Files.writeString(CODEX.resolve(id + ".jsonl"), Json.write(Map.of("ordinal", 0, "type", "session_meta", "payload", meta))
                + "\n" + inherited + start + "\n" + Json.write(Map.of("ordinal", 3, "type", "event_msg", "payload", count))
                + "\n" + end + "\n");
    }

    private static void appendCodexPrompt(String id, Instant timestamp, String text) throws Exception {
        var item = Map.of("type", "UserMessage", "content", List.of(Map.of("type", "input_text", "text", text)));
        String event = Json.write(Map.of("type", "event_msg", "timestamp", timestamp.toString(),
                "payload", Map.of("type", "item_completed", "item", item)));
        Files.writeString(CODEX.resolve(id + ".jsonl"), event + "\n", java.nio.file.StandardOpenOption.APPEND);
    }

    private static String claudeRow(String type, String id, String cwd, Instant timestamp, Map<String, Object> message) {
        return Json.write(Map.of("type", type, "sessionId", id, "cwd", cwd, "timestamp", timestamp.toString(), "message", message));
    }

    private static String statusSample(String id, Instant timestamp, int percentage) {
        return Json.write(Map.of("sessionId", id, "ts", timestamp.toString(),
                "rateLimits", Map.of("five_hour", Map.of("used_percentage", percentage, "resets_at", 1800000000))));
    }
}
