package io.metricfolio.lab.collect;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@SuppressWarnings("unchecked")
class LogParserTest {

    @TempDir
    Path tmp;

    static String codexSession(String cwd) {
        return String.join("\n",
                "{\"timestamp\":\"2026-12-09T10:00:00.000Z\",\"type\":\"session_meta\",\"payload\":{\"id\":\"s1\",\"cwd\":\"" + cwd + "\"}}",
                "{\"timestamp\":\"2026-12-09T10:00:00.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"t1\",\"turn_attribution\":{\"turn_id\":\"t1\",\"turn_trigger\":\"composer\"}}}",
                "{\"timestamp\":\"2026-12-09T10:00:00.100Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"item_completed\",\"item\":{\"type\":\"UserMessage\"}}}",
                "{\"timestamp\":\"2026-12-09T10:00:05.000Z\",\"type\":\"response_item\",\"payload\":{\"type\":\"custom_tool_call\",\"name\":\"exec\",\"input\":\"cat C:\\\\skills\\\\debugging\\\\SKILL.md\"}}",
                "{\"timestamp\":\"2026-12-09T10:00:06.000Z\",\"type\":\"response_item\",\"payload\":{\"type\":\"function_call\",\"name\":\"spawn_agent\",\"arguments\":\"{}\"}}",
                "{\"timestamp\":\"2026-12-09T10:00:07.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"token_count\",\"info\":{\"total_token_usage\":{\"input_tokens\":1000,\"cached_input_tokens\":600,\"output_tokens\":200,\"reasoning_output_tokens\":50}},\"rate_limits\":{\"primary\":{\"used_percent\":10,\"window_minutes\":300,\"resets_at\":1800000000},\"secondary\":{\"used_percent\":20,\"window_minutes\":10080,\"resets_at\":1800500000}}}}",
                "{\"timestamp\":\"2026-12-09T10:10:00.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"t1\"}}",
                // 사용자 입력 대기 5분 후 두 번째 턴(재작업)
                "{\"timestamp\":\"2026-12-09T10:15:00.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"t2\",\"turn_attribution\":{\"turn_id\":\"t2\",\"turn_trigger\":\"composer\"}}}",
                "{\"timestamp\":\"2026-12-09T10:15:00.100Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"item_completed\",\"item\":{\"type\":\"UserMessage\"}}}",
                "{\"timestamp\":\"2026-12-09T10:15:01.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"g1\",\"turn_attribution\":{\"turn_id\":\"g1\",\"turn_trigger\":\"guardian_review\"}}}",
                "{\"timestamp\":\"2026-12-09T10:15:02.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"g1\"}}",
                "{\"timestamp\":\"2026-12-09T10:16:00.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"token_count\",\"info\":{\"total_token_usage\":{\"input_tokens\":3000,\"cached_input_tokens\":2000,\"output_tokens\":500,\"reasoning_output_tokens\":120}},\"rate_limits\":{\"primary\":{\"used_percent\":14,\"window_minutes\":300,\"resets_at\":1800000000},\"secondary\":{\"used_percent\":21,\"window_minutes\":10080,\"resets_at\":1800500000}}}}",
                "{\"timestamp\":\"2026-12-09T10:17:00.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"t2\"}}");
    }

    @Test
    void codexMetricsFollowAgreedDefinitions() throws Exception {
        Path f = tmp.resolve("rollout.jsonl");
        Files.writeString(f, codexSession("C:\\\\lab\\\\ws"));
        assertThat(CodexLogParser.sessionCwd(f)).isEqualTo("C:\\lab\\ws");

        ParsedLog log = new CodexLogParser().parse(List.of(f));
        Map<String, Object> m = MetricsBuilder.build(log, List.of(), "codex");

        Map<?, ?> time = (Map<String, Object>) m.get("time");
        // 10:00~10:10(600초) + 10:15~10:17(120초), 사용자 대기 5분 제외
        assertThat(time.get("agentWorkSeconds")).isEqualTo(720.0);
        assertThat(time.get("elapsedSeconds")).isEqualTo(1020.0);

        Map<?, ?> tokens = (Map<String, Object>) m.get("tokens");
        assertThat(tokens.get("input")).isEqualTo(3000L);
        assertThat(tokens.get("output")).isEqualTo(500L);
        assertThat(tokens.get("reasoning")).isEqualTo(120L);

        Map<?, ?> five = (Map<String, Object>) ((Map<String, Object>) m.get("usage")).get("fiveHour");
        assertThat(five.get("status")).isEqualTo("COLLECTED");
        assertThat(five.get("start")).isEqualTo(10.0);
        assertThat(five.get("end")).isEqualTo(14.0);
        assertThat(five.get("deltaPp")).isEqualTo(4.0);

        Map<?, ?> interaction = (Map<String, Object>) m.get("interaction");
        assertThat(interaction.get("interventions")).isEqualTo(1);
        assertThat(interaction.get("rework")).isEqualTo(1L);

        Map<?, ?> process = (Map<String, Object>) m.get("process");
        assertThat((Map<String, Object>) process.get("skills")).containsEntry("debugging", 1);
        assertThat(process.get("delegations")).isEqualTo(1);
        assertThat(process.get("toolCalls")).isEqualTo(2);
    }

    /** 최신 Codex(codex-tui)는 사용자 턴의 turn_trigger를 "user"로 기록한다. 실제 로그의 이벤트 모양을 그대로 따른다. */
    @Test
    void codexUserTriggerTurnsAreCollectedAndUnknownTriggersAreReportedNotDropped() throws Exception {
        Path f = tmp.resolve("rollout-user-trigger.jsonl");
        Files.writeString(f, String.join("\n",
                "{\"timestamp\":\"2026-12-12T10:56:32.000Z\",\"type\":\"session_meta\",\"payload\":{\"id\":\"s2\",\"cwd\":\"C:\\\\lab\\\\ws\",\"thread_source\":\"user\",\"originator\":\"codex-tui\"}}",
                "{\"timestamp\":\"2026-12-12T10:56:32.788Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_attribution\":{\"turn_id\":\"u1\",\"turn_trigger\":\"user\",\"parent_turn_id\":null,\"root_turn_id\":\"u1\"},\"turn_id\":\"u1\",\"root_turn_id\":\"u1\",\"started_at\":1797072992}}",
                "{\"timestamp\":\"2026-12-12T10:56:34.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"item_completed\",\"item\":{\"type\":\"UserMessage\"}}}",
                "{\"timestamp\":\"2026-12-12T10:58:32.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"u1\",\"root_turn_id\":\"u1\",\"started_at\":1797072992,\"completed_at\":1797073112,\"duration_ms\":120000}}",
                // 자동 검토(guardian)는 에이전트 작업 시간에 넣지 않는다.
                "{\"timestamp\":\"2026-12-12T10:58:40.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"g1\",\"turn_attribution\":{\"turn_id\":\"g1\",\"turn_trigger\":\"guardian_review\"}}}",
                "{\"timestamp\":\"2026-12-12T10:58:50.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"g1\"}}",
                // 중단된 사용자 턴을 이어받는 daemon_recovery는 같은 요청의 작업이므로 작업 시간에 포함한다(재작업은 아님).
                "{\"timestamp\":\"2026-12-12T11:00:00.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"r1\",\"turn_attribution\":{\"turn_id\":\"r1\",\"turn_trigger\":\"daemon_recovery\"}}}",
                "{\"timestamp\":\"2026-12-12T11:00:30.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"r1\"}}",
                // 알 수 없는 trigger는 조용히 버리지 않고 제외했다는 경고를 남긴다.
                "{\"timestamp\":\"2026-12-12T11:10:00.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"x1\",\"turn_attribution\":{\"turn_id\":\"x1\",\"turn_trigger\":\"future_trigger\"}}}",
                "{\"timestamp\":\"2026-12-12T11:10:30.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"x1\"}}"));

        ParsedLog log = new CodexLogParser().parse(List.of(f));
        Map<String, Object> m = MetricsBuilder.build(log, List.of(), "codex");

        Map<?, ?> time = (Map<String, Object>) m.get("time");
        assertThat(time.get("status")).isEqualTo("COLLECTED");
        assertThat(time.get("agentWorkSeconds")).isEqualTo(149.212); // user 10:56:32.788~10:58:32.000 + daemon_recovery 30초
        assertThat(log.warnings).anyMatch(w -> w.contains("future_trigger")).noneMatch(w -> w.contains("daemon_recovery"));
        // daemon_recovery는 사용자가 새로 시작한 턴이 아니므로 재작업으로 세지 않는다.
        assertThat(log.turns).filteredOn(ParsedLog.Turn::userInitiated).hasSize(1);
        assertThat(log.warnings).noneMatch(w -> w.contains("guardian_review"));
    }

    /** 실제 로그 모양: 사용자 턴이 turn_aborted로 끝난 직후 daemon_recovery 턴이 새 turn_id로 이어받는다. */
    @Test
    void codexDaemonRecoveryAfterAbortCountsAsWorkTimeButNotRework() throws Exception {
        Path f = tmp.resolve("rollout-recovery.jsonl");
        Files.writeString(f, String.join("\n",
                "{\"timestamp\":\"2026-12-12T00:21:33.000Z\",\"type\":\"session_meta\",\"payload\":{\"id\":\"s4\",\"cwd\":\"C:\\\\lab\\\\ws\",\"thread_source\":\"user\"}}",
                "{\"timestamp\":\"2026-12-12T00:21:33.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"a\",\"turn_attribution\":{\"turn_id\":\"a\",\"turn_trigger\":\"user\"}}}",
                "{\"timestamp\":\"2026-12-12T00:21:35.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"item_completed\",\"item\":{\"type\":\"UserMessage\"}}}",
                "{\"timestamp\":\"2026-12-12T00:24:41.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"turn_aborted\",\"turn_id\":\"a\",\"reason\":\"interrupted\"}}",
                "{\"timestamp\":\"2026-12-12T00:24:41.100Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"b\",\"turn_attribution\":{\"turn_id\":\"b\",\"turn_trigger\":\"daemon_recovery\"}}}",
                "{\"timestamp\":\"2026-12-12T00:42:32.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"b\"}}"));
        Map<String, Object> m = MetricsBuilder.build(new CodexLogParser().parse(List.of(f)), List.of(), "codex");
        Map<?, ?> time = (Map<String, Object>) m.get("time");
        // 3분 8초(사용자 턴) + 17분 50.9초(이어받은 턴)
        assertThat(time.get("agentWorkSeconds")).isEqualTo(188.0 + 1070.9);
        Map<?, ?> interaction = (Map<String, Object>) m.get("interaction");
        assertThat(interaction.get("rework")).isEqualTo(0L);
        assertThat(interaction.get("interventions")).isEqualTo(0);
    }

    @Test
    void codexWithoutAnyRecognizedTurnStaysNotCollectedWithReason() throws Exception {
        Path f = tmp.resolve("rollout-unknown-only.jsonl");
        Files.writeString(f, String.join("\n",
                "{\"timestamp\":\"2026-12-12T11:00:00.000Z\",\"type\":\"session_meta\",\"payload\":{\"id\":\"s3\",\"cwd\":\"C:\\\\lab\\\\ws\"}}",
                "{\"timestamp\":\"2026-12-12T11:00:00.100Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"x1\",\"turn_attribution\":{\"turn_id\":\"x1\",\"turn_trigger\":\"future_trigger\"}}}",
                "{\"timestamp\":\"2026-12-12T11:00:30.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"x1\"}}"));
        Map<String, Object> m = MetricsBuilder.build(new CodexLogParser().parse(List.of(f)), List.of(), "codex");
        Map<String, Object> time = (Map<String, Object>) m.get("time");
        assertThat(time.get("status")).isEqualTo("NOT_COLLECTED");
        assertThat(time).doesNotContainKey("agentWorkSeconds");
        assertThat((List<String>) m.get("warnings")).anyMatch(w -> w.contains("future_trigger"));
    }

    @Test
    void usageResetIsNotComparableAndMissingIsNotZero() {
        var samples = List.of(
                new ParsedLog.RateSample(java.time.Instant.parse("2026-12-09T10:00:00Z"), 80.0, 1800000000L, null, null, "t"),
                new ParsedLog.RateSample(java.time.Instant.parse("2026-12-09T11:00:00Z"), 3.0, 1800018000L, null, null, "t"));
        Map<String, Object> five = MetricsBuilder.window(samples, ParsedLog.RateSample::fiveHourPct, ParsedLog.RateSample::fiveHourResetsAt, "5시간");
        assertThat(five.get("status")).isEqualTo("NOT_COMPARABLE");
        assertThat(five).doesNotContainKey("deltaPp");

        Map<String, Object> weekly = MetricsBuilder.window(samples, ParsedLog.RateSample::weeklyPct, ParsedLog.RateSample::weeklyResetsAt, "주간");
        assertThat(weekly.get("status")).isEqualTo("NOT_COLLECTED");
        assertThat(weekly).doesNotContainKeys("start", "end", "deltaPp");
    }

    @Test
    void claudeTranscriptDedupesUsageAndSeparatesSkillsToolsDelegation() throws Exception {
        String cwd = "C:\\\\lab\\\\ws";
        Path f = tmp.resolve("s.jsonl");
        Files.writeString(f, String.join("\n",
                "{\"type\":\"user\",\"cwd\":\"" + cwd + "\",\"sessionId\":\"c1\",\"timestamp\":\"2026-12-09T10:00:00Z\",\"message\":{\"role\":\"user\",\"content\":\"TASK.md를 수행하세요\"}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T10:00:10Z\",\"message\":{\"id\":\"m1\",\"content\":[{\"type\":\"tool_use\",\"name\":\"Skill\",\"input\":{\"skill\":\"hansam:design\"}}],\"usage\":{\"input_tokens\":10,\"cache_creation_input_tokens\":100,\"cache_read_input_tokens\":0,\"output_tokens\":20}}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T10:00:11Z\",\"message\":{\"id\":\"m1\",\"content\":[{\"type\":\"tool_use\",\"name\":\"Bash\",\"input\":{}}],\"usage\":{\"input_tokens\":10,\"cache_creation_input_tokens\":100,\"cache_read_input_tokens\":0,\"output_tokens\":20}}}",
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T10:00:12Z\",\"toolUseResult\":{},\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"content\":\"ok\"}]}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T10:05:00Z\",\"message\":{\"id\":\"m2\",\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"tool_use\",\"name\":\"Agent\",\"input\":{\"subagent_type\":\"reviewer\"}}],\"usage\":{\"input_tokens\":5,\"cache_read_input_tokens\":50,\"output_tokens\":30,\"output_tokens_details\":{\"thinking_tokens\":7}}}}",
                "{\"type\":\"user\",\"isMeta\":true,\"timestamp\":\"2026-12-09T10:05:01Z\",\"message\":{\"role\":\"user\",\"content\":\"meta\"}}",
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T10:20:00Z\",\"message\":{\"role\":\"user\",\"content\":\"버튼 색을 고쳐 주세요\"}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T10:22:00Z\",\"message\":{\"id\":\"m3\",\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"done\"}],\"usage\":{\"input_tokens\":1,\"output_tokens\":2}}}"));
        assertThat(ClaudeLogParser.firstCwd(f)).isEqualTo("C:\\lab\\ws");
        assertThat(ClaudeLogParser.encodeProjectDir("C:\\lab\\ws")).isEqualTo("C--lab-ws");

        ParsedLog log = new ClaudeLogParser().parse(List.of(new ClaudeLogParser.Source(f, false)));
        Map<String, Object> m = MetricsBuilder.build(log, List.of(), "statusline");
        Map<?, ?> tokens = (Map<String, Object>) m.get("tokens");
        assertThat(tokens.get("input")).isEqualTo(16L);
        assertThat(tokens.get("cacheWrite")).isEqualTo(100L);
        assertThat(tokens.get("cachedInput")).isEqualTo(50L);
        assertThat(tokens.get("output")).isEqualTo(52L);
        assertThat(tokens.get("reasoning")).isEqualTo(7L);

        Map<?, ?> time = (Map<String, Object>) m.get("time");
        assertThat(time.get("agentWorkSeconds")).isEqualTo(300.0 + 120.0);
        Map<?, ?> interaction = (Map<String, Object>) m.get("interaction");
        assertThat(interaction.get("userMessages")).isEqualTo(2);
        assertThat(interaction.get("rework")).isEqualTo(1L);
        Map<?, ?> process = (Map<String, Object>) m.get("process");
        assertThat((List<Object>) process.get("skillSequence")).containsExactly("hansam:design");
        assertThat((Map<String, Object>) process.get("tools")).containsEntry("Bash", 1).containsEntry("Skill", 1).containsEntry("Agent", 1);
        assertThat(process.get("delegations")).isEqualTo(1);

        Map<?, ?> five = (Map<String, Object>) ((Map<String, Object>) m.get("usage")).get("fiveHour");
        assertThat(five.get("status")).isEqualTo("NOT_COLLECTED");
    }

    @Test
    void statusLineSnapshotsProvideClaudeUsage() throws Exception {
        Path f = tmp.resolve("claude-usage.jsonl");
        Files.writeString(f, String.join("\n",
                "{\"ts\":\"2026-12-09T10:00:00Z\",\"rateLimits\":null}",
                "{\"ts\":\"2026-12-09T10:01:00Z\",\"rateLimits\":{\"five_hour\":{\"used_percentage\":12.5,\"resets_at\":1800000000},\"seven_day\":{\"used_percentage\":30,\"resets_at\":1800500000}}}",
                "garbage",
                "{\"ts\":\"2026-12-09T10:30:00Z\",\"rateLimits\":{\"five_hour\":{\"used_percentage\":19,\"resets_at\":1800000000},\"seven_day\":{\"used_percentage\":31.5,\"resets_at\":1800500000}}}"));
        var samples = CollectionService.readStatusLine(f);
        assertThat(samples).hasSize(2);
        Map<String, Object> weekly = MetricsBuilder.window(samples, ParsedLog.RateSample::weeklyPct, ParsedLog.RateSample::weeklyResetsAt, "주간");
        assertThat(weekly.get("deltaPp")).isEqualTo(1.5);
    }

    @Test
    void claudeMidTurnMessageIsInterventionNotReworkAndCompactSummaryIgnored() throws Exception {
        Path f = tmp.resolve("mid.jsonl");
        Files.writeString(f, String.join("\n",
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T10:00:00Z\",\"message\":{\"role\":\"user\",\"content\":\"과제 수행\"}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T10:01:00Z\",\"message\":{\"id\":\"a1\",\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\",\"name\":\"Bash\",\"input\":{}}]}}",
                // 작업 중 사용자가 추가 지시(개입) → 새 턴이 아님
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T10:02:00Z\",\"message\":{\"role\":\"user\",\"content\":\"테스트도 추가해 주세요\"}}",
                // 자동 압축 요약은 사용자 메시지가 아님
                "{\"type\":\"user\",\"isCompactSummary\":true,\"timestamp\":\"2026-12-09T10:03:00Z\",\"message\":{\"role\":\"user\",\"content\":\"This session is being continued from a previous conversation\"}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T10:05:00Z\",\"message\":{\"id\":\"a2\",\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"완료\"}]}}",
                // 사용자 입력 대기 10분 후 재작업 요청, 중단 후 종료
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T10:15:00Z\",\"message\":{\"role\":\"user\",\"content\":\"색을 바꿔 주세요\"}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T10:16:00Z\",\"message\":{\"id\":\"a3\",\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\",\"name\":\"Edit\",\"input\":{}}]}}",
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T10:17:00Z\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"[Request interrupted by user]\"}]}}"));
        ParsedLog log = new ClaudeLogParser().parse(List.of(new ClaudeLogParser.Source(f, false)));
        Map<String, Object> m = MetricsBuilder.build(log, List.of(), "statusline");
        Map<String, Object> interaction = (Map<String, Object>) m.get("interaction");
        assertThat(interaction.get("userMessages")).isEqualTo(3);
        assertThat(interaction.get("interventions")).isEqualTo(2);
        assertThat(interaction.get("rework")).isEqualTo(1L);
        // 10:00~10:05(300초) + 10:15~10:17(120초)
        assertThat(((Map<String, Object>) m.get("time")).get("agentWorkSeconds")).isEqualTo(420.0);
    }

    @Test
    void codexSubagentSessionsCountTokensButNotUserInput() throws Exception {
        Path parent = tmp.resolve("parent.jsonl");
        Files.writeString(parent, codexSession("C:\\\\lab\\\\ws"));
        Path guardian = tmp.resolve("guardian.jsonl");
        Files.writeString(guardian, String.join("\n",
                "{\"timestamp\":\"2026-12-09T10:15:01.000Z\",\"type\":\"session_meta\",\"payload\":{\"id\":\"g\",\"cwd\":\"C:\\\\lab\\\\ws\",\"source\":{\"subagent\":{\"other\":\"guardian\"}},\"thread_source\":\"guardian_review\"}}",
                "{\"timestamp\":\"2026-12-09T10:15:01.100Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"x\"}}",
                "{\"timestamp\":\"2026-12-09T10:15:01.200Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"item_completed\",\"item\":{\"type\":\"UserMessage\"}}}",
                "{\"timestamp\":\"2026-12-09T10:15:30.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"token_count\",\"info\":{\"total_token_usage\":{\"input_tokens\":100,\"output_tokens\":10}}}}",
                "{\"timestamp\":\"2026-12-09T10:15:31.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"x\"}}"));
        ParsedLog log = new CodexLogParser().parse(List.of(parent, guardian));
        Map<String, Object> m = MetricsBuilder.build(log, List.of(), "codex");
        assertThat(((Map<String, Object>) m.get("interaction")).get("interventions")).isEqualTo(1);
        assertThat(((Map<String, Object>) m.get("time")).get("agentWorkSeconds")).isEqualTo(720.0);
        assertThat(((Map<String, Object>) m.get("tokens")).get("input")).isEqualTo(3100L);
    }

    @Test
    void buildOutputFilterKeepsSourceFoldersNamedLikeBuildDirs() {
        assertThat(io.metricfolio.lab.support.Files2.notBuildOutput(Path.of("src/build/BuildController.ts"))).isTrue();
        assertThat(io.metricfolio.lab.support.Files2.notBuildOutput(Path.of("src/main/java/app/target/Target.java"))).isTrue();
        assertThat(io.metricfolio.lab.support.Files2.notBuildOutput(Path.of("dist/index.html"))).isFalse();
        assertThat(io.metricfolio.lab.support.Files2.notBuildOutput(Path.of("target/app.jar"))).isFalse();
        assertThat(io.metricfolio.lab.support.Files2.notBuildOutput(Path.of("frontend/coverage/x.json"))).isFalse();
        assertThat(io.metricfolio.lab.support.Files2.notBuildOutput(Path.of("frontend/src/node_modules/x.js"))).isFalse();
    }

    @Test
    void claudeErrorEndsTurnSoWaitingForLimitResetIsNotWorkTime() throws Exception {
        Path f = tmp.resolve("err.jsonl");
        Files.writeString(f, String.join("\n",
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T10:00:00Z\",\"message\":{\"role\":\"user\",\"content\":\"과제 수행\"}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T10:01:00Z\",\"message\":{\"id\":\"b1\",\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\",\"name\":\"Bash\",\"input\":{}}]}}",
                // 사용량 한도 도달: 합성 오류 응답으로 턴 종료
                "{\"type\":\"assistant\",\"isApiErrorMessage\":true,\"timestamp\":\"2026-12-09T10:02:00Z\",\"message\":{\"id\":\"b2\",\"model\":\"<synthetic>\",\"stop_reason\":\"stop_sequence\",\"content\":[{\"type\":\"text\",\"text\":\"limit reached\"}]}}",
                // 3시간 뒤 사용자가 계속 요청(새 턴)
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T13:00:00Z\",\"message\":{\"role\":\"user\",\"content\":\"계속\"}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T13:01:00Z\",\"message\":{\"id\":\"b3\",\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\",\"name\":\"Bash\",\"input\":{}}]}}",
                // 도구 실행 중 중단(도구 결과와 함께 기록)
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T13:02:00Z\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"content\":\"[Request interrupted inside file]\"},{\"type\":\"text\",\"text\":\"[Request interrupted by user for tool use]\"}]}}",
                // 백그라운드 작업 완료 알림으로 에이전트가 다시 일함(사용자 메시지 아님)
                "{\"type\":\"user\",\"timestamp\":\"2026-12-09T13:10:00Z\",\"message\":{\"role\":\"user\",\"content\":\"<task-notification>done</task-notification>\"}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-12-09T13:11:00Z\",\"message\":{\"id\":\"b4\",\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}}"));
        ParsedLog log = new ClaudeLogParser().parse(List.of(new ClaudeLogParser.Source(f, false)));
        Map<String, Object> m = MetricsBuilder.build(log, List.of(), "statusline");
        // 120초 + 120초 + 60초, 한도 대기 3시간과 중단 후 대기는 제외
        assertThat(((Map<String, Object>) m.get("time")).get("agentWorkSeconds")).isEqualTo(300.0);
        Map<String, Object> interaction = (Map<String, Object>) m.get("interaction");
        assertThat(interaction.get("userMessages")).isEqualTo(2);
        assertThat(interaction.get("rework")).isEqualTo(1L);
    }

    @Test
    void codexSubagentMarkedWithStringSourceIsExcluded() throws Exception {
        Path f = tmp.resolve("review.jsonl");
        Files.writeString(f, String.join("\n",
                "{\"timestamp\":\"2026-12-09T10:00:00.000Z\",\"type\":\"session_meta\",\"payload\":{\"id\":\"r\",\"cwd\":\"C:\\\\lab\\\\ws\",\"source\":{\"subagent\":\"review\"}}}",
                "{\"timestamp\":\"2026-12-09T10:00:01.000Z\",\"type\":\"event_msg\",\"payload\":{\"type\":\"item_completed\",\"item\":{\"type\":\"UserMessage\"}}}"));
        ParsedLog log = new CodexLogParser().parse(List.of(f));
        assertThat(log.userMessages).isEmpty();
        assertThat(log.sessions.get(0).kind()).isEqualTo("subagent");
    }
}
