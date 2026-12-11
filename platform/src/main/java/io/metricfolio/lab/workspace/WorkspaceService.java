package io.metricfolio.lab.workspace;

import io.metricfolio.lab.LabProperties;
import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.store.Records.Group;
import io.metricfolio.lab.support.Files2;
import io.metricfolio.lab.support.Json;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 비교군·과제·반복 실행별 독립 작업 공간을 준비한다. 작업 공간에는 해당 과제의 공통 자료와 측정 보조 파일만 들어가며
 * 다른 비교군의 결과는 포함하지 않는다.
 */
@Service
public class WorkspaceService {

    public static final String MEASURE_DIR = ".metricfolio";
    public static final String CLAUDE_USAGE_FILE = "claude-usage.jsonl";
    public static final Path CLAUDE_SETTINGS = Path.of(MEASURE_DIR, "claude-settings.json");

    private final LabProperties properties;

    public WorkspaceService(LabProperties properties) {
        this.properties = properties;
    }

    public Path workspacesRoot() {
        return properties.homePath().resolve("workspaces");
    }

    public Path workspaceDir(long experimentId, String benchmarkId, long groupId, int attempt) {
        return workspacesRoot().resolve("exp" + experimentId).resolve(benchmarkId).resolve("g" + groupId + "-run" + attempt);
    }

    /**
     * 플랫폼이 만든 작업 공간만 지운다. 저장된 경로가 이 실행의 표준 경로이고 작업 공간 루트 안에 있을 때만 삭제하며
     * 심볼릭 링크는 따라가지 않고 링크 자체만 지운다.
     */
    public void deleteWorkspace(long experimentId, String benchmarkId, long groupId, int attempt, String storedDir) {
        Path expected = workspaceDir(experimentId, benchmarkId, groupId, attempt).toAbsolutePath().normalize();
        Path stored = Path.of(storedDir).toAbsolutePath().normalize();
        if (!stored.equals(expected) || !stored.startsWith(workspacesRoot().toAbsolutePath().normalize())) {
            throw new IllegalStateException("플랫폼이 관리하는 작업 공간이 아니어서 삭제하지 않았습니다: " + storedDir);
        }
        Files2.deleteTree(stored);
        if (Files.exists(stored, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("작업 공간을 완전히 지우지 못했습니다: " + stored);
        }
    }

    /** 실험 폴더(exp{id})가 비어 있으면 지운다. */
    public void deleteExperimentDirIfEmpty(long experimentId) {
        Path dir = workspacesRoot().resolve("exp" + experimentId);
        try (var children = Files.isDirectory(dir) ? Files.walk(dir) : java.util.stream.Stream.<Path>empty()) {
            if (children.noneMatch(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))) {
                Files2.deleteTree(dir);
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** 에이전트를 Claude Code로 바꾼 뒤에도 직접 실행의 구독 사용률 기록이 동작하도록 작업 공간 설정을 맞춘다. */
    public void syncAgentSettings(Path workspace, Group group) {
        if ("claude-code".equals(group.agent()) && Files.isDirectory(workspace.resolve(MEASURE_DIR), LinkOption.NOFOLLOW_LINKS)
                && !Files.exists(workspace.resolve(".claude").resolve("settings.json"), LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(workspace.resolve(MEASURE_DIR).resolve("statusline.mjs"))) {
            installClaudeStatusLine(workspace, true);
        }
    }

    public void prepareDelegationSettings(Path workspace) {
        if (!Files.isDirectory(workspace, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(workspace.resolve(MEASURE_DIR), LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(workspace.resolve(MEASURE_DIR).resolve("statusline.mjs"))
                || Files.isSymbolicLink(workspace.resolve(CLAUDE_SETTINGS))) {
            throw new IllegalStateException("준비된 결과물 작업 공간이 필요합니다.");
        }
        if (!Files.exists(workspace.resolve(CLAUDE_SETTINGS), LinkOption.NOFOLLOW_LINKS)) {
            installClaudeStatusLine(workspace, false);
        }
    }

    /** 새 작업 공간을 만든다. 이미 존재하면 실패한다(이전 실행을 덮어쓰지 않음). */
    public Path prepare(Path dir, long runId, Benchmark benchmark, Group group) {
        if (Files.exists(dir)) {
            throw new IllegalStateException("작업 공간이 이미 존재합니다: " + dir);
        }
        Files2.copyTree(benchmark.starterDir(), dir, rel -> true);
        Files2.writeString(dir.resolve("TASK.md"), benchmark.prompt());

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("runId", runId);
        meta.put("benchmark", benchmark.id());
        meta.put("benchmarkVersion", benchmark.version());
        meta.put("benchmarkHash", benchmark.hash());
        meta.put("preparedAt", Instant.now().toString());
        Files2.writeString(dir.resolve(MEASURE_DIR).resolve("run.json"), Json.pretty(meta));
        Files2.writeString(dir.resolve(MEASURE_DIR).resolve("README.md"),
                """
                이 디렉터리는 Metricfolio 측정용입니다.

                과제 수행 중 이 디렉터리의 측정 파일을 수정하지 마세요.
                """);

        installClaudeStatusLine(dir, "claude-code".equals(group.agent()));
        return dir;
    }

    /**
     * Claude Code는 대화 기록에 구독 사용률을 남기지 않으므로 statusLine 입력의 rate_limits를 작업 공간에 기록한다.
     * 대화형 CLI 세션에서만 실행되며, 기록이 없으면 사용률은 미수집으로 표시된다.
     */
    private void installClaudeStatusLine(Path dir, boolean directClaude) {
        Path script = dir.resolve(MEASURE_DIR).resolve("statusline.mjs");
        Files2.writeString(script, STATUSLINE_SCRIPT);
        String hostScript = properties.toHostPath(script);
        Map<String, Object> statusLine = new LinkedHashMap<>();
        statusLine.put("type", "command");
        statusLine.put("command", "node \"" + hostScript + "\"");
        statusLine.put("padding", 0);
        String settings = Json.pretty(Map.of("statusLine", statusLine));
        Files2.writeString(dir.resolve(CLAUDE_SETTINGS), settings);
        if (directClaude) {
            Files2.writeString(dir.resolve(".claude").resolve("settings.json"), settings);
        }
    }

    static final String STATUSLINE_SCRIPT = """
            // Metricfolio 측정용 Claude Code statusLine. 수정하지 마세요.
            // statusLine 입력의 rate_limits(5시간·주간 사용률)를 원본 그대로 기록한다.
            import { appendFileSync } from 'node:fs';
            import { dirname, join } from 'node:path';
            import { fileURLToPath } from 'node:url';

            let raw = '';
            process.stdin.setEncoding('utf8');
            process.stdin.on('data', (c) => { raw += c; });
            process.stdin.on('end', () => {
              let input = {};
              try { input = JSON.parse(raw); } catch { /* ignore */ }
              const rl = input.rate_limits ?? null;
              const record = { ts: new Date().toISOString(), sessionId: input.session_id ?? null, model: input.model?.id ?? null, rateLimits: rl };
              try { appendFileSync(join(dirname(fileURLToPath(import.meta.url)), '%s'), JSON.stringify(record) + '\\n'); } catch { /* ignore */ }
              const pct = (w) => (w && typeof w.used_percentage === 'number' ? `${w.used_percentage}%%` : '-');
              process.stdout.write(`Metricfolio 측정 중 · 5h ${pct(rl?.five_hour)} · 7d ${pct(rl?.seven_day)}`);
            });
            """.formatted(CLAUDE_USAGE_FILE);
}
