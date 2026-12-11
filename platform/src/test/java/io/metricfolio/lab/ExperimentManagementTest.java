package io.metricfolio.lab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.metricfolio.lab.experiment.RunLifecycleService;
import io.metricfolio.lab.experiment.RunLocks;
import io.metricfolio.lab.experiment.RunPrompts;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.support.Json;
import io.metricfolio.lab.web.Fmt;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** 실험·실행 관리(생성·수정·삭제·초기화), 직접 실행 세션 식별, 결과 비교의 과제 전환을 정상 진입점(HTTP)으로 검증한다. */
@SpringBootTest
@AutoConfigureMockMvc
class ExperimentManagementTest {

    static final Path HOME;
    static final Path CODEX;
    static final Path CLAUDE;

    static {
        try {
            HOME = Files.createTempDirectory("mf-mgmt-home");
            CODEX = Files.createTempDirectory("mf-mgmt-codex");
            CLAUDE = Files.createTempDirectory("mf-mgmt-claude");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:mem:mgmt;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH");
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
    JdbcClient jdbc;
    @Autowired
    LabProperties properties;
    @Autowired
    RunLocks locks;
    @Autowired
    RunLifecycleService lifecycle;

    private long experiment(String name, String agent) throws Exception {
        mvc.perform(post("/experiments").param("name", name).param("agent", agent).param("model", "m-" + agent).param("effort", "high"))
                .andExpect(status().is3xxRedirection());
        return store.experiments().stream().filter(e -> e.name().equals(name)).findFirst().orElseThrow().id();
    }

    private Run prepare(long experimentId, String benchmark) throws Exception {
        // 신규 실험은 최신 과제만 연결한다. 이전 버전 과제를 쓰는 테스트는 이미 연결된 기존 실험을 흉내 내 연결해 둔다.
        if (!store.experimentBenchmarks(experimentId).contains(benchmark)) {
            store.addExperimentBenchmark(experimentId, benchmark);
        }
        long group = store.groups(experimentId).get(0).id();
        int before = store.runs(experimentId).size();
        mvc.perform(post("/experiments/" + experimentId + "/runs").param("groupId", "" + group).param("benchmarkId", benchmark))
                .andExpect(status().is3xxRedirection());
        List<Run> runs = store.runs(experimentId);
        assertThat(runs).hasSize(before + 1);
        Run created = runs.stream().filter(r -> r.benchmarkId().equals(benchmark)).reduce((a, b) -> b).orElseThrow();
        // 가짜 에이전트 로그의 턴이 수집 시점(측정 구간 컷오프) 이전에 끝나도록 실행 시작 시각을 과거로 옮긴다.
        jdbc.sql("update run set created_at = ? where id = ?").param(java.sql.Timestamp.from(created.createdAt().minusSeconds(3600)))
                .param(created.id()).update();
        return store.run(created.id()).orElseThrow();
    }

    private void collect(Run run) throws Exception {
        mvc.perform(post("/runs/" + run.id() + "/submit")).andExpect(status().is3xxRedirection());
    }

    private Path runDir(Run run) {
        return HOME.resolve("runs").resolve("run" + run.id());
    }

    private String cwd(Run run) {
        return properties.toHostPath(Path.of(run.workspaceDir()));
    }

    @Nested
    @DisplayName("실험 생성·목록·수정")
    class ExperimentForms {

        @Test
        @DisplayName("신규 실험은 하나의 실행 조건과 모든 벤치마크를 가지며 목록에는 간소화된 열만 표시한다")
        void createsSingleConditionExperimentWithAllBenchmarks() throws Exception {
            long id = experiment("Single condition", "codex");

            assertThat(store.groups(id)).singleElement().satisfies(g -> {
                assertThat(g.label()).isEqualTo("Single condition");
                assertThat(g.agent()).isEqualTo("codex");
                assertThat(g.reasoningEffort()).isEqualTo("high");
            });
            assertThat(store.experimentBenchmarks(id)).hasSize(3);
            mvc.perform(post("/experiments").param("name", " ").param("agent", "codex").param("model", "x")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("실험 이름을 입력하세요")));
            mvc.perform(post("/experiments").param("name", "bad").param("agent", "other").param("model", "x")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("지원하지 않는 에이전트")));
            mvc.perform(get("/experiments")).andExpect(status().isOk()).andExpect(content().string(containsString("추론 강도")))
                    .andExpect(content().string(not(containsString("실행 수"))))
                    .andExpect(content().string(not(containsString("비교군"))));
            mvc.perform(get("/experiments/new")).andExpect(status().isOk()).andExpect(content().string(not(containsString("비교군 추가"))))
                    .andExpect(content().string(not(containsString("워크플로우"))));
        }

        @Test
        @DisplayName("실험 정보 수정은 이름·조건만 바꾸고 기존 수집 측정값은 그대로 둔다")
        void editsMetadataWithoutTouchingCollectedEvidence() throws Exception {
            long id = experiment("Before edit", "codex");
            Run run = prepare(id, "tower-defense");
            collect(run);
            String metricsBefore = store.latestCollection(run.id()).orElseThrow().metricsJson();
            long group = store.groups(id).get(0).id();
            assertThat(Path.of(run.workspaceDir()).resolve(".claude/settings.json")).doesNotExist();

            mvc.perform(post("/experiments/" + id + "/edit").param("name", "After edit").param("description", "정정")
                    .param("groupId", "" + group).param("agent", "claude-code").param("model", "m2").param("effort", "low"))
                    .andExpect(status().is3xxRedirection());

            assertThat(store.experiment(id).orElseThrow().name()).isEqualTo("After edit");
            assertThat(store.groups(id).get(0).label()).isEqualTo("After edit");
            assertThat(store.groups(id).get(0).agent()).isEqualTo("claude-code");
            assertThat(store.latestCollection(run.id()).orElseThrow().metricsJson()).isEqualTo(metricsBefore);
            assertThat(Path.of(run.workspaceDir()).resolve(".claude/settings.json")).doesNotExist();
            mvc.perform(get("/runs/" + run.id())).andExpect(status().isOk()).andExpect(content().string(containsString("After edit")))
                    .andExpect(content().string(containsString("Claude Code")));
            mvc.perform(post("/experiments/" + id + "/edit").param("name", "x").param("groupId", "" + group).param("agent", "codex")
                    .param("model", " ")).andExpect(status().isOk()).andExpect(content().string(containsString("모델을 입력하세요")));
            mvc.perform(get("/experiments/" + id + "/edit")).andExpect(status().isOk());
        }
    }

    @Nested
    @DisplayName("실행 화면의 프롬프트와 지표")
    class RunPage {

        @Test
        @DisplayName("직접 실행 프롬프트에는 표식과 경로가 없고 외부 실행 프롬프트는 접힌 선택 영역에 있다")
        void showsDirectPromptWithoutMarkerAndExternalPromptAsOptional() throws Exception {
            long id = experiment("Prompt", "codex");
            Run run = prepare(id, "tower-defense");
            String page = mvc.perform(get("/runs/" + run.id())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

            assertThat(RunPrompts.direct()).isEqualTo("""
                    TASK.md에 정의된 과제를 수행하세요.

                    과제 수행 과정에서 설계, 구현, 테스트, 리뷰 등에 필요한 Skill을 적절히 선택하고 활용하세요.

                    사용하는 Skill의 절차를 준수하고, 해당 작업에 필요한 참조 문서와 기술별 지침을 충분히 확인하여 적용하세요.""");
            String direct = page.substring(page.indexOf("id=\"direct-prompt\""), page.indexOf("id=\"external-prompt\""));
            assertThat(direct).contains("TASK.md에 정의된 과제를 수행하세요.").doesNotContain(run.sessionMarker())
                    .doesNotContain(run.workspaceDir()).doesNotContain("Metricfolio run");
            assertThat(page).doesNotContain("id=\"external-run\" open");
            assertThat(page.substring(page.indexOf("id=\"external-prompt\""))).contains("[Metricfolio run " + run.sessionMarker() + "]")
                    .contains("Skill을 적절히 선택하고 활용하세요");
            assertThat(page).contains("data-copy=\"#review-request\"").contains(RunPrompts.REVIEW_REQUEST);
            // 사전 로그 감지 버튼은 접힌 선택 영역 안에만 있다.
            assertThat(page.indexOf("로그 감지")).isGreaterThan(page.indexOf("id=\"external-run\""));
        }

        @Test
        @DisplayName("측정 화면은 에이전트 작업 시간만 분·초로 표시하고 개입·재작업·경과 시간은 표시하지 않는다")
        void showsOnlyAgentWorkTimeInMinutesAndSeconds() throws Exception {
            long id = experiment("Metrics", "codex");
            Run run = prepare(id, "tower-defense");
            String main = UUID.randomUUID().toString();
            Instant start = run.createdAt().plusMillis(5);
            codexLog(main, cwd(run), start, null, 3);
            hook("codex", main, cwd(run), start, "start", null, "10:1", null);
            hook("codex", main, cwd(run), start.plusNanos(1), "prompt", null, "10:1", null);
            Thread.sleep(30);
            collect(run);

            var stored = Json.tree(store.latestCollection(run.id()).orElseThrow().metricsJson());
            assertThat(stored.path("time").has("agentWorkSeconds")).isTrue();
            assertThat(stored.path("time").has("elapsedSeconds")).isTrue();
            assertThat(stored.has("interaction")).isTrue();
            String page = mvc.perform(get("/runs/" + run.id())).andReturn().getResponse().getContentAsString();
            assertThat(page).contains("에이전트 작업 시간").contains("0분 5초")
                    .doesNotContain("사용자 개입").doesNotContain("재작업").doesNotContain("전체 경과 시간");
        }

        @Test
        @DisplayName("시간과 차이는 분·초로 통일한다")
        void formatsAgentTimeAndDelta() {
            Fmt fmt = new Fmt();
            assertThat(fmt.agentTime(45)).isEqualTo("0분 45초");
            assertThat(fmt.agentTime(263)).isEqualTo("4분 23초");
            assertThat(fmt.agentTime(1235.4)).isEqualTo("20분 35초");
            assertThat(fmt.agentTime(4500)).isEqualTo("75분 0초");
            assertThat(fmt.agentTime(null)).isEqualTo("—");
            assertThat(fmt.timeDelta(263, 1235)).isEqualTo("+16분 12초");
            assertThat(fmt.timeDelta(1235, 263)).isEqualTo("-16분 12초");
            assertThat(fmt.timeDelta(60, 60)).isEqualTo("0분 0초");
            assertThat(fmt.timeDelta(null, 60)).isEqualTo("—");
        }

        @Test
        @DisplayName("대시보드에는 수집 실행 수와 최근 실행 영역이 없다")
        void dashboardIsSimplified() throws Exception {
            long id = experiment("Dash", "codex");
            collect(prepare(id, "tower-defense"));
            mvc.perform(get("/")).andExpect(status().isOk()).andExpect(content().string(not(containsString("최근 실행"))))
                    .andExpect(content().string(not(containsString("개 실행 수집됨"))))
                    .andExpect(content().string(containsString("최근 실험"))).andExpect(content().string(containsString("새 실험")))
                    .andExpect(content().string(containsString("결과 비교로 이동")));
        }
    }

    @Nested
    @DisplayName("실행 삭제")
    class Deletion {

        @Test
        @DisplayName("확인 없이는 삭제하지 않고 확인하면 선택한 실행의 자료만 지우며 원본 로그와 다른 실행은 보존한다")
        void deletesOnlyConfirmedRun() throws Exception {
            long id = experiment("Delete run", "codex");
            Run first = prepare(id, "tower-defense");
            Run second = prepare(id, "tower-defense");
            collect(first);
            collect(second);
            mvc.perform(post("/runs/" + first.id() + "/evaluations").param("visual", "4").param("usability", "4").param("interaction", "4")
                    .param("stability", "4").param("satisfaction", "4")).andExpect(status().is3xxRedirection());
            mvc.perform(post("/runs/" + first.id() + "/code-evaluations").param("architecture", "3").param("separationOfConcerns", "3")
                    .param("conventions", "3").param("maintainability", "3").param("testQuality", "3")).andExpect(status().is3xxRedirection());
            Path agentLog = Files.writeString(CODEX.resolve("keep-original.jsonl"), "원본 로그\n");
            Path events = Files.createDirectories(HOME.resolve(".session-events"));
            Path marker = Files.writeString(events.resolve("keep.json"), "{}");

            mvc.perform(get("/runs/" + first.id() + "/delete")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("되돌릴 수 없습니다")))
                    .andExpect(content().string(containsString("원본 세션 로그")))
                    .andExpect(content().string(containsString("취소")));
            mvc.perform(post("/runs/" + first.id() + "/delete")).andExpect(status().isBadRequest());
            assertThat(store.run(first.id())).isPresent();
            assertThat(Path.of(first.workspaceDir())).exists();

            mvc.perform(post("/runs/" + first.id() + "/delete").param("confirm", "true")).andExpect(status().is3xxRedirection());

            assertThat(store.run(first.id())).isEmpty();
            for (String table : List.of("collection", "validation", "ai_review", "user_evaluation", "user_code_evaluation", "run_event",
                    "run_agent_session", "collected_agent_session")) {
                assertThat(jdbc.sql("select count(*) from " + table + " where run_id = ?").param(first.id()).query(Integer.class).single())
                        .as(table).isZero();
            }
            assertThat(Path.of(first.workspaceDir())).doesNotExist();
            assertThat(runDir(first)).doesNotExist();
            assertThat(store.run(second.id())).isPresent();
            assertThat(Path.of(second.workspaceDir())).exists();
            assertThat(store.collections(second.id())).isNotEmpty();
            assertThat(agentLog).exists();
            assertThat(marker).exists();
            mvc.perform(get("/experiments/" + id)).andExpect(status().isOk());
            mvc.perform(get("/runs/" + first.id())).andExpect(status().isNotFound());
            assertThat(prepare(id, "tower-defense").attempt()).isEqualTo(3);
        }

        @Test
        @DisplayName("실험 삭제는 모든 하위 실행을 지우되 다른 실험은 유지한다")
        void deletesWholeExperiment() throws Exception {
            long doomed = experiment("Delete experiment", "codex");
            long other = experiment("Keep experiment", "codex");
            Run a = prepare(doomed, "tower-defense");
            Run b = prepare(doomed, "traffic-sim");
            Run kept = prepare(other, "tower-defense");
            collect(a);
            collect(kept);

            mvc.perform(get("/experiments/" + doomed + "/delete")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("실행 2개")));
            mvc.perform(post("/experiments/" + doomed + "/delete")).andExpect(status().isBadRequest());
            assertThat(store.experiment(doomed)).isPresent();
            mvc.perform(post("/experiments/" + doomed + "/delete").param("confirm", "true")).andExpect(status().is3xxRedirection());

            assertThat(store.experiment(doomed)).isEmpty();
            assertThat(store.groups(doomed)).isEmpty();
            assertThat(store.experimentBenchmarks(doomed)).isEmpty();
            assertThat(store.run(a.id())).isEmpty();
            assertThat(store.run(b.id())).isEmpty();
            assertThat(Path.of(a.workspaceDir())).doesNotExist();
            assertThat(HOME.resolve("workspaces").resolve("exp" + doomed)).doesNotExist();
            assertThat(runDir(a)).doesNotExist();
            assertThat(store.experiment(other)).isPresent();
            assertThat(Path.of(kept.workspaceDir())).exists();
            assertThat(store.collections(kept.id())).isNotEmpty();
        }

        @Test
        @DisplayName("검증이 실행 중이거나 다른 작업이 진행 중이면 삭제·초기화를 거절하고 아무것도 지우지 않는다")
        void refusesWhileBusy() throws Exception {
            long id = experiment("Busy", "codex");
            Run run = prepare(id, "tower-defense");
            collect(run);
            long validation = store.createValidation(run.id(), store.latestCollection(run.id()).orElseThrow().id());

            mvc.perform(post("/runs/" + run.id() + "/delete").param("confirm", "true")).andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("공통 검증이 실행 중")));
            assertThat(store.run(run.id()).orElseThrow().status()).isNotEqualTo("DELETING");
            assertThat(Path.of(run.workspaceDir())).exists();
            mvc.perform(post("/experiments/" + id + "/delete").param("confirm", "true")).andExpect(status().is3xxRedirection());
            assertThat(store.experiment(id)).isPresent();
            mvc.perform(post("/runs/" + run.id() + "/reset").param("confirm", "true")).andExpect(status().is3xxRedirection());
            assertThat(store.collections(run.id())).isNotEmpty();

            store.finishValidation(validation, "ERROR", null, "test");
            locks.exclusive(run.id(), () -> assertThatThrownBy(() -> lifecycle.deleteRun(run.id()))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("다른 작업이 진행 중"));
            assertThat(store.run(run.id())).isPresent();
        }

        @Test
        @DisplayName("정리에 실패하면 성공으로 표시하지 않고 실패 상태로 남기며 같은 요청으로 이어서 정리한다")
        void failedCleanupStaysVisibleAndCanBeRetried() throws Exception {
            long id = experiment("Failure", "codex");
            Run run = prepare(id, "tower-defense");
            collect(run);
            Path outside = Files.createDirectories(Files.createTempDirectory("mf-outside").resolve("not-managed"));
            Path precious = Files.writeString(outside.resolve("keep.txt"), "플랫폼 밖 자료");
            jdbc.sql("update run set workspace_dir = ? where id = ?").param(outside.toString()).param(run.id()).update();

            mvc.perform(post("/runs/" + run.id() + "/delete").param("confirm", "true")).andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("플랫폼이 관리하는 작업 공간이 아니어서")));

            assertThat(precious).exists();
            assertThat(store.run(run.id()).orElseThrow().status()).isEqualTo("DELETE_FAILED");
            mvc.perform(get("/experiments/" + id)).andExpect(content().string(containsString("삭제 실패")));
            mvc.perform(post("/runs/" + run.id() + "/submit")).andExpect(status().isBadRequest());
            assertThat(store.runsForBenchmark("tower-defense")).extracting(Run::id).doesNotContain(run.id());

            jdbc.sql("update run set workspace_dir = ? where id = ?").param(run.workspaceDir()).param(run.id()).update();
            mvc.perform(post("/runs/" + run.id() + "/delete").param("confirm", "true")).andExpect(status().is3xxRedirection());
            assertThat(store.run(run.id())).isEmpty();
            assertThat(Path.of(run.workspaceDir())).doesNotExist();
        }
    }

    @Nested
    @DisplayName("실행 초기화")
    class Reset {

        @Test
        @DisplayName("같은 회차를 초기 작업 공간으로 되돌리고 이전 수집·평가를 정리하며 이전 세션은 다시 섞이지 않는다")
        void resetsToPreparedStateAndSeparatesOldSessions() throws Exception {
            long id = experiment("Reset", "codex");
            Run run = prepare(id, "tower-defense");
            Run neighbor = prepare(id, "tower-defense");
            Path workspace = Path.of(run.workspaceDir());
            Files.writeString(workspace.resolve("src/core/mine.ts"), "export const mine = 1;\n");
            String oldSession = UUID.randomUUID().toString();
            Instant oldTime = run.createdAt().plusMillis(1);
            codexLog(oldSession, cwd(run), oldTime, null, 5);
            hook("codex", oldSession, cwd(run), oldTime, "start", null, "10:1", null);
            hook("codex", oldSession, cwd(run), oldTime.plusNanos(1), "prompt", null, "10:1", null);
            Thread.sleep(20);
            collect(run);
            collect(neighbor);
            assertThat(Json.tree(store.latestCollection(run.id()).orElseThrow().metricsJson()).path("linkedAgentSessionId").asString())
                    .isEqualTo(oldSession);
            assertThat(store.run(run.id()).orElseThrow().sessionCutoff()).isNotNull();
            mvc.perform(post("/runs/" + run.id() + "/evaluations").param("visual", "4").param("usability", "4").param("interaction", "4")
                    .param("stability", "4").param("satisfaction", "4")).andExpect(status().is3xxRedirection());
            long neighborCollection = store.latestCollection(neighbor.id()).orElseThrow().id();

            mvc.perform(get("/runs/" + run.id() + "/reset")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("되돌릴 수 없습니다")));
            mvc.perform(post("/runs/" + run.id() + "/reset")).andExpect(status().isBadRequest());
            assertThat(store.collections(run.id())).isNotEmpty();
            mvc.perform(post("/runs/" + run.id() + "/reset").param("confirm", "true")).andExpect(status().is3xxRedirection());

            Run reset = store.run(run.id()).orElseThrow();
            assertThat(reset.attempt()).isEqualTo(run.attempt());
            assertThat(reset.sessionMarker()).isEqualTo(run.sessionMarker());
            assertThat(reset.status()).isEqualTo("PREPARED");
            assertThat(reset.submittedAt()).isNull();
            assertThat(reset.sessionCutoff()).isNull();
            assertThat(reset.resetAt()).isNotNull();
            assertThat(store.collections(run.id())).isEmpty();
            assertThat(store.userEvaluations(run.id())).isEmpty();
            assertThat(store.events(run.id())).extracting(e -> e.type()).containsExactly("RESET");
            assertThat(runDir(run)).doesNotExist();
            assertThat(workspace.resolve("src/core/mine.ts")).doesNotExist();
            assertThat(workspace.resolve("TASK.md")).exists();
            assertThat(workspace.resolve(".metricfolio/run.json")).exists();
            assertThat(store.latestCollection(neighbor.id()).orElseThrow().id()).isEqualTo(neighborCollection);
            assertThat(CODEX.resolve(oldSession + ".jsonl")).exists();

            // 초기화 이전 세션은 연결하지 않고, 초기화 이후 새 세션만 같은 회차에서 수집한다.
            collect(reset);
            assertThat(store.latestCollection(run.id()).orElseThrow().status()).isEqualTo("INCOMPLETE");
            assertThat(store.latestCollection(run.id()).orElseThrow().sourcesJson()).doesNotContain(oldSession);
            String fresh = UUID.randomUUID().toString();
            Instant freshTime = store.run(run.id()).orElseThrow().resetAt().plusMillis(2);
            codexLog(fresh, cwd(run), freshTime, null, 9);
            hook("codex", fresh, cwd(run), freshTime, "start", null, "20:1", null);
            hook("codex", fresh, cwd(run), freshTime.plusNanos(1), "prompt", null, "20:1", null);
            Thread.sleep(20);
            mvc.perform(post("/runs/" + run.id() + "/collect")).andExpect(status().is3xxRedirection());
            var metrics = Json.tree(store.latestCollection(run.id()).orElseThrow().metricsJson());
            assertThat(metrics.path("linkedAgentSessionId").asString()).isEqualTo(fresh);
            assertThat(metrics.path("tokens").path("input").asInt()).isEqualTo(9);
            assertThat(store.latestCollection(run.id()).orElseThrow().sourcesJson()).doesNotContain(oldSession);
        }

        @Test
        @DisplayName("과제 정의가 준비 시점과 달라졌으면 초기화하지 않는다")
        void refusesWhenBenchmarkChanged() throws Exception {
            long id = experiment("Reset drift", "codex");
            Run run = prepare(id, "tower-defense");
            collect(run);
            jdbc.sql("update run set benchmark_hash = 'changed' where id = ?").param(run.id()).update();

            mvc.perform(post("/runs/" + run.id() + "/reset").param("confirm", "true")).andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("과제 정의가 바뀌어")));
            assertThat(store.collections(run.id())).isNotEmpty();
            assertThat(store.run(run.id()).orElseThrow().status()).isNotEqualTo("RESETTING");
        }
    }

    @Nested
    @DisplayName("작업 공간 직접 실행의 자동 세션 식별")
    class DirectRun {

        @Test
        @DisplayName("표식 없이 작업 공간에서 시작한 최상위 세션과 하위·위임 세션을 연결하고 무관한 세션은 제외한다")
        void identifiesMainSessionFromWorkspace() throws Exception {
            long id = experiment("Direct", "codex");
            Run run = prepare(id, "tower-defense");
            String cwd = cwd(run);
            String main = UUID.randomUUID().toString();
            String nativeChild = UUID.randomUUID().toString();
            String delegate = UUID.randomUUID().toString();
            String unrelated = UUID.randomUUID().toString();
            Instant time = run.createdAt().plusMillis(3);
            codexLog(main, cwd, time, null, 3);
            codexLog(nativeChild, cwd, time, main, 2);
            codexLog(delegate, cwd, time, null, 7);
            codexLog(unrelated, "C:/somewhere/else", time, null, 99);
            hook("codex", main, cwd, time, "start", null, "10:1", null);
            hook("codex", main, cwd, time.plusNanos(1), "prompt", null, "10:1", null);
            hook("codex", delegate, cwd, time.plusNanos(2), "start", null, "20:1", "10:1");
            hook("codex", delegate, cwd, time.plusNanos(3), "prompt", null, "20:1", "10:1");
            hook("codex", unrelated, "C:/somewhere/else", time, "start", null, "30:1", null);
            hook("codex", unrelated, "C:/somewhere/else", time.plusNanos(1), "prompt", null, "30:1", null);
            Thread.sleep(30);

            collect(run);

            var collection = store.latestCollection(run.id()).orElseThrow();
            var metrics = Json.tree(collection.metricsJson());
            assertThat(collection.status()).as(collection.metricsJson()).isEqualTo("COLLECTED");
            assertThat(metrics.path("sessionIdentification").asString()).isEqualTo("WORKSPACE");
            assertThat(metrics.path("linkedAgentSessionId").asString()).isEqualTo(main);
            assertThat(metrics.path("providerTokens").path("openai").path("input").asInt()).isEqualTo(12);
            assertThat(collection.sourcesJson()).doesNotContain(unrelated);
            mvc.perform(get("/runs/" + run.id())).andExpect(content().string(containsString("결과물 작업 공간에서 시작한 세션")));
        }

        @Test
        @DisplayName("작업 공간에서 시작한 최상위 세션이 여러 개이면 임의로 고르지 않고 수집 불완전과 대응 방법을 안내한다")
        void refusesToGuessWhenSeveralTopLevelSessionsExist() throws Exception {
            long id = experiment("Direct ambiguous", "codex");
            Run run = prepare(id, "tower-defense");
            String cwd = cwd(run);
            Instant time = run.createdAt().plusMillis(3);
            for (int i = 0; i < 2; i++) {
                String session = UUID.randomUUID().toString();
                codexLog(session, cwd, time, null, 4);
                hook("codex", session, cwd, time, "start", null, (40 + i) + ":1", null);
                hook("codex", session, cwd, time.plusNanos(1), "prompt", null, (40 + i) + ":1", null);
            }
            Thread.sleep(30);

            collect(run);

            var collection = store.latestCollection(run.id()).orElseThrow();
            assertThat(collection.status()).isEqualTo("INCOMPLETE");
            assertThat(collection.metricsJson()).contains("최상위 세션이 2개");
            assertThat(Json.tree(collection.metricsJson()).has("linkedAgentSessionId")).isFalse();
            mvc.perform(get("/runs/" + run.id())).andExpect(content().string(containsString("수집이 완전하지 않습니다")))
                    .andExpect(content().string(containsString("예외 복구")));
        }

        @Test
        @DisplayName("작업 공간 직접 실행에서 세션 ID만 입력해 수동 연결할 수 있다")
        void manualLinkWithSessionIdOnly() throws Exception {
            long id = experiment("Direct manual", "codex");
            Run run = prepare(id, "tower-defense");
            String session = UUID.randomUUID().toString();
            Instant time = run.createdAt().plusMillis(3);
            codexLog(session, cwd(run), time, null, 6);
            mvc.perform(post("/runs/" + run.id() + "/agent-session").param("cwd", "").param("sessionId", session))
                    .andExpect(status().is3xxRedirection());
            assertThat(store.agentSession(run.id()).orElseThrow().cwd()).isEqualTo(cwd(run));

            collect(run);

            var metrics = Json.tree(store.latestCollection(run.id()).orElseThrow().metricsJson());
            assertThat(metrics.path("sessionIdentification").asString()).isEqualTo("MANUAL");
            assertThat(metrics.path("tokens").path("input").asInt()).isEqualTo(6);
            mvc.perform(post("/runs/" + run.id() + "/agent-session").param("cwd", cwd(run)).param("sessionId", ""))
                    .andExpect(status().isBadRequest());
        }
    }

    @Nested
    @DisplayName("결과 비교")
    class Compare {

        @Test
        @DisplayName("과제를 바꿔도 좌우 실험·회차를 유지하고 대응 실행이 없으면 없음으로 표시하며 다시 바꾸면 복원한다")
        void keepsSelectionsWhenSwitchingBenchmark() throws Exception {
            long one = experiment("Compare one", "codex");
            long two = experiment("Compare two", "claude-code");
            Run oneTower = prepare(one, "tower-defense");
            Run oneTraffic = prepare(one, "traffic-sim");
            Run twoTower = prepare(two, "tower-defense");
            collect(oneTower);
            String left = one + "-" + oneTower.groupId() + "-1";
            String right = two + "-" + twoTower.groupId() + "-1";

            String page = mvc.perform(get("/compare").param("benchmark", "tower-defense").param("left", left).param("right", right))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(page).contains("Compare one · #1").contains("Compare two · #1").contains("주요 측정값").doesNotContain("이 과제의 실행 없음");
            // 결과 비교 배치: 선택 → 실제 결과물 → 주요 측정값 → 나머지 영역
            assertThat(page.indexOf("class=\"card selector\"")).isLessThan(page.indexOf("id=\"artifacts\""));
            assertThat(page.indexOf("id=\"artifacts\"")).isLessThan(page.indexOf("<h3>주요 측정값"));
            assertThat(page.indexOf("<h3>주요 측정값")).isLessThan(page.indexOf("<h3>실행 조건</h3>"));
            assertThat(page.indexOf("<h3>실행 조건</h3>")).isLessThan(page.indexOf("<h3>개발 효율성"));

            String switched = mvc.perform(get("/compare").param("benchmark", "traffic-sim").param("left", left).param("right", right))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(switched).contains("Compare one · #1").contains("Compare two · #1 — 이 과제의 실행 없음")
                    .contains("value=\"" + right + "\"").contains("value=\"" + left + "\"");
            assertThat(switched).contains("/runs/" + oneTraffic.id());
            mvc.perform(get("/compare").param("benchmark", "tower-defense").param("left", "" + oneTower.id()).param("right", right))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("value=\"" + left + "\"")));
        }

        @Test
        @DisplayName("사용자 코드 품질 평가는 제품 경험 평가·독립 AI 리뷰와 별도로 저장·비교되고 미평가를 0점으로 취급하지 않는다")
        void storesCodeQualityEvaluationSeparately() throws Exception {
            long id = experiment("Code eval", "codex");
            Run run = prepare(id, "tower-defense");
            Run other = prepare(id, "tower-defense");
            collect(run);
            collect(other);
            String back = "/compare?benchmark=tower-defense&left=" + id + "-" + run.groupId() + "-1&right=" + id + "-" + run.groupId() + "-2";

            mvc.perform(post("/runs/" + run.id() + "/code-evaluations").param("architecture", "9").param("separationOfConcerns", "3")
                    .param("conventions", "3").param("maintainability", "3").param("testQuality", "3")).andExpect(status().isBadRequest());
            mvc.perform(post("/runs/" + run.id() + "/code-evaluations").param("architecture", "5").param("separationOfConcerns", "4")
                    .param("conventions", "3").param("maintainability", "2").param("testQuality", "1").param("comment", "구조 좋음")
                    .param("back", back)).andExpect(status().is3xxRedirection());

            var saved = store.userCodeEvaluations(run.id()).get(0);
            assertThat(saved.score("architecture")).isEqualTo(5);
            assertThat(saved.score("testQuality")).isEqualTo(1);
            assertThat(saved.collectionId()).isEqualTo(store.latestCollection(run.id()).orElseThrow().id());
            assertThat(store.userEvaluations(run.id())).isEmpty();
            assertThat(store.userCodeEvaluations(other.id())).isEmpty();
            mvc.perform(get(back)).andExpect(status().isOk()).andExpect(content().string(containsString("구조 좋음")))
                    .andExpect(content().string(containsString("사용자 코드 품질 평가")))
                    .andExpect(content().string(containsString("독립 AI 리뷰")))
                    .andExpect(content().string(containsString("미평가")));
            mvc.perform(post("/runs/" + run.id() + "/collect")).andExpect(status().is3xxRedirection());
            mvc.perform(get("/runs/" + run.id())).andExpect(content().string(containsString("이전 수집본 평가")));
        }
    }

    @Nested
    @DisplayName("독립 리뷰 지적 사항")
    class ReviewFindings {

        @Test
        @DisplayName("100자를 넘는 실험 이름·긴 모델·추론 강도는 500이 아니라 입력 오류로 거절한다")
        void rejectsOverlongInputsInsteadOfFailingInTheDatabase() throws Exception {
            String longName = "n".repeat(101);
            mvc.perform(post("/experiments").param("name", longName).param("agent", "codex").param("model", "m"))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("100자 이하")));
            mvc.perform(post("/experiments").param("name", "ok").param("agent", "codex").param("model", "m".repeat(201)))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("200자 이하")));
            mvc.perform(post("/experiments").param("name", "ok-effort").param("agent", "codex").param("model", "m")
                    .param("effort", "e".repeat(51))).andExpect(status().isOk()).andExpect(content().string(containsString("50자 이하")));
            assertThat(store.experiments()).extracting(e -> e.name()).doesNotContain(longName, "ok", "ok-effort");

            long id = experiment("n".repeat(100), "codex");
            long group = store.groups(id).get(0).id();
            mvc.perform(post("/experiments/" + id + "/edit").param("name", longName).param("groupId", "" + group)
                    .param("agent", "codex").param("model", "m")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("100자 이하")));
            assertThat(store.experiment(id).orElseThrow().name()).hasSize(100);
        }

        @Test
        @DisplayName("작업 공간 준비 중 중단되어 PREPARING으로 남은 실행은 재시작 복구 뒤 삭제할 수 있다")
        void interruptedPreparationCanBeDeletedAfterRecovery() throws Exception {
            long id = experiment("Interrupted", "codex");
            Run run = prepare(id, "tower-defense");
            jdbc.sql("update run set status = 'PREPARING' where id = ?").param(run.id()).update();
            mvc.perform(post("/runs/" + run.id() + "/delete").param("confirm", "true")).andExpect(status().is3xxRedirection())
                    .andExpect(flash().attribute("error", containsString("작업 공간을 준비 중")));
            assertThat(store.run(run.id())).isPresent();

            assertThat(store.failInterruptedPreparations()).isGreaterThanOrEqualTo(1);

            assertThat(store.run(run.id()).orElseThrow().status()).isEqualTo("PREPARE_FAILED");
            mvc.perform(post("/runs/" + run.id() + "/delete").param("confirm", "true")).andExpect(status().is3xxRedirection());
            assertThat(store.run(run.id())).isEmpty();
        }

        @Test
        @DisplayName("삭제·초기화 중이거나 실패한 실행은 세션 연결·위임 설정·평가 패키지 내보내기도 거절한다")
        void blockedRunsRejectEveryMutatingEndpoint() throws Exception {
            long id = experiment("Blocked", "codex");
            Run run = prepare(id, "tower-defense");
            collect(run);
            for (String blocked : List.of("RESETTING", "RESET_FAILED", "DELETING", "DELETE_FAILED")) {
                jdbc.sql("update run set status = ? where id = ?").param(blocked).param(run.id()).update();
                mvc.perform(post("/runs/" + run.id() + "/agent-session").param("cwd", "").param("sessionId", UUID.randomUUID().toString()))
                        .andExpect(status().isBadRequest());
                mvc.perform(post("/runs/" + run.id() + "/delegation-settings")).andExpect(status().isBadRequest());
                mvc.perform(get("/runs/" + run.id() + "/review-package")).andExpect(status().isBadRequest());
            }
            assertThat(store.agentSession(run.id())).isEmpty();
            assertThat(store.events(run.id())).extracting(e -> e.type()).doesNotContain("REVIEW_PACKAGE_EXPORTED");
        }

        @Test
        @DisplayName("실험 정보를 수정해도 이미 수집을 시작한 실행의 작업 공간에는 에이전트 설정 파일을 쓰지 않는다")
        void editDoesNotWriteIntoCollectedWorkspaces() throws Exception {
            long id = experiment("Edit scope", "codex");
            Run collected = prepare(id, "tower-defense");
            Run fresh = prepare(id, "traffic-sim");
            collect(collected);
            long group = store.groups(id).get(0).id();

            mvc.perform(post("/experiments/" + id + "/edit").param("name", "Edit scope").param("groupId", "" + group)
                    .param("agent", "claude-code").param("model", "m").param("effort", "low")).andExpect(status().is3xxRedirection());

            assertThat(Path.of(collected.workspaceDir()).resolve(".claude/settings.json")).doesNotExist();
            assertThat(Path.of(fresh.workspaceDir()).resolve(".claude/settings.json")).exists();
        }

        @Test
        @DisplayName("돌아갈 주소에 역슬래시가 있으면 따르지 않고 실행 화면으로 이동한다")
        void backParameterRejectsBackslashRedirects() throws Exception {
            long id = experiment("Back", "codex");
            Run run = prepare(id, "tower-defense");
            collect(run);
            for (String back : List.of("/\\evil.example", "//evil.example", "https://evil.example", "/ok\nSet-Cookie: x")) {
                mvc.perform(post("/runs/" + run.id() + "/code-evaluations").param("architecture", "3").param("separationOfConcerns", "3")
                        .param("conventions", "3").param("maintainability", "3").param("testQuality", "3").param("back", back))
                        .andExpect(status().is3xxRedirection())
                        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl("/runs/" + run.id() + "#user-code-evaluation"));
            }
        }
    }

    // ---------- fixtures ----------

    /** 프로세스 식별자는 실제로는 전역에서 유일하므로, 테스트마다 고유한 접두어를 붙여 서로의 이벤트가 섞이지 않게 한다. */
    private final String processScope = UUID.randomUUID().toString().substring(0, 8) + "-";

    private void hook(String agent, String id, String cwd, Instant at, String kind, String marker, String process,
            String parent) throws Exception {
        process = process == null ? null : processScope + process;
        parent = parent == null ? null : processScope + parent;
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
        Files.writeString(directory.resolve(UUID.randomUUID() + ".json"), Json.write(event));
    }

    private static void codexLog(String id, String cwd, Instant startedAt, String parent, int input) throws Exception {
        Map<String, Object> meta = new LinkedHashMap<>(Map.of("id", id, "cwd", cwd, "timestamp", startedAt.toString()));
        if (parent != null) {
            meta.put("thread_source", "subagent");
            meta.put("parent_thread_id", parent);
        }
        Map<String, Object> count = Map.of("type", "token_count", "info", Map.of("total_token_usage", Map.of("input_tokens", input)));
        String start = Json.write(Map.of("type", "event_msg", "timestamp", startedAt.toString(), "payload",
                Map.of("type", "task_started", "turn_id", id, "turn_attribution", Map.of("turn_trigger", "exec"))));
        String end = Json.write(Map.of("type", "event_msg", "timestamp", startedAt.plusSeconds(5).toString(), "payload",
                Map.of("type", "task_complete", "turn_id", id)));
        Files.writeString(CODEX.resolve(id + ".jsonl"), Json.write(Map.of("ordinal", 0, "type", "session_meta", "payload", meta))
                + "\n" + start + "\n" + Json.write(Map.of("ordinal", 3, "type", "event_msg", "payload", count)) + "\n" + end + "\n");
    }
}
