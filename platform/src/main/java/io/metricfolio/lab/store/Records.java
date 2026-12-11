package io.metricfolio.lab.store;

import java.time.Instant;

/** 저장소 레코드 모음. */
public final class Records {

    private Records() {
    }

    public record Experiment(long id, String name, String description, Instant createdAt) {
    }

    public record Group(long id, long experimentId, String label, String agent, String model, String reasoningEffort,
            String workflow, String workflowVersion, String instructions) {

        public String agentName() {
            return switch (agent) {
                case "codex" -> "Codex";
                case "claude-code" -> "Claude Code";
                default -> agent;
            };
        }
    }

    public record Run(long id, long experimentId, long groupId, String benchmarkId, String benchmarkVersion, String benchmarkHash,
            int attempt, String status, String workspaceDir, String blindId, Instant createdAt, Instant submittedAt,
            String sessionMarker, Instant sessionCutoff, Instant resetAt) {

        /** 이 시각 이후에 시작한 에이전트 세션만 이 실행에 연결할 수 있다(초기화한 실행은 초기화 시각). */
        public Instant sessionBaseline() {
            return resetAt != null ? resetAt : createdAt;
        }
    }

    public record RunEvent(long id, long runId, Instant at, String type, String detail) {
    }

    public record AgentSession(String cwd, String sessionId) {
    }

    public record Collection(long id, long runId, Instant collectedAt, String status, String metricsJson, String sourcesJson,
            String snapshotDir) {
    }

    public record Validation(long id, long runId, long collectionId, Instant startedAt, Instant finishedAt, String status,
            String resultJson, String log) {
    }

    public record Review(long id, long runId, Instant importedAt, boolean valid, String errors, String rawJson,
            String reviewerModel, String reviewerEffort, String scoresJson) {
    }

    public record UserEvaluation(long id, long runId, Instant createdAt, int visual, int usability, int interaction, int stability,
            int satisfaction, String comment) {
    }

    public record UserCodeEvaluation(long id, long runId, Long collectionId, Instant createdAt, int architecture,
            int separationOfConcerns, int conventions, int maintainability, int testQuality, String comment) {

        public int score(String key) {
            return switch (key) {
                case "architecture" -> architecture;
                case "separationOfConcerns" -> separationOfConcerns;
                case "conventions" -> conventions;
                case "maintainability" -> maintainability;
                case "testQuality" -> testQuality;
                default -> throw new IllegalArgumentException(key);
            };
        }
    }
}
