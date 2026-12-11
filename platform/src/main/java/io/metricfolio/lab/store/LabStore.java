package io.metricfolio.lab.store;

import io.metricfolio.lab.store.Records.AgentSession;
import io.metricfolio.lab.store.Records.Collection;
import io.metricfolio.lab.store.Records.Experiment;
import io.metricfolio.lab.store.Records.Group;
import io.metricfolio.lab.store.Records.Review;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.store.Records.RunEvent;
import io.metricfolio.lab.store.Records.UserCodeEvaluation;
import io.metricfolio.lab.store.Records.UserEvaluation;
import io.metricfolio.lab.store.Records.Validation;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** JDBC 기반 저장소. 측정·평가 결과는 원본 근거를 보존하기 위해 텍스트 JSON으로 저장한다. */
@Repository
public class LabStore {

    private final JdbcClient jdbc;

    public LabStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private long insert(String sql, Object... params) {
        KeyHolder keys = new GeneratedKeyHolder();
        JdbcClient.StatementSpec spec = jdbc.sql(sql);
        for (Object p : params) {
            spec = spec.param(p);
        }
        spec.update(keys, "id");
        return keys.getKey().longValue();
    }

    // ---------- experiments ----------

    private static final RowMapper<Experiment> EXPERIMENT = (rs, i) -> new Experiment(rs.getLong("id"), rs.getString("name"),
            rs.getString("description"), instant(rs, "created_at"));

    public long createExperiment(String name, String description) {
        return insert("insert into experiment (name, description, created_at) values (?, ?, ?)", name, description, ts(Instant.now()));
    }

    public void addExperimentBenchmark(long experimentId, String benchmarkId) {
        jdbc.sql("insert into experiment_benchmark (experiment_id, benchmark_id) values (?, ?)").param(experimentId).param(benchmarkId).update();
    }

    public List<Experiment> experiments() {
        return jdbc.sql("select * from experiment order by created_at desc, id desc").query(EXPERIMENT).list();
    }

    public Optional<Experiment> experiment(long id) {
        return jdbc.sql("select * from experiment where id = ?").param(id).query(EXPERIMENT).optional();
    }

    public void updateExperiment(long id, String name, String description) {
        jdbc.sql("update experiment set name = ?, description = ? where id = ?").param(name).param(description).param(id).update();
    }

    public List<String> experimentBenchmarks(long experimentId) {
        return jdbc.sql("select benchmark_id from experiment_benchmark where experiment_id = ? order by benchmark_id").param(experimentId)
                .query(String.class).list();
    }

    // ---------- groups ----------

    private static final RowMapper<Group> GROUP = (rs, i) -> new Group(rs.getLong("id"), rs.getLong("experiment_id"), rs.getString("label"),
            rs.getString("agent"), rs.getString("model"), rs.getString("reasoning_effort"), rs.getString("workflow"),
            rs.getString("workflow_version"), rs.getString("instructions"));

    public long createGroup(long experimentId, String label, String agent, String model, String effort, String workflow, String version,
            String instructions) {
        return insert("insert into comparison_group (experiment_id, label, agent, model, reasoning_effort, workflow, workflow_version, instructions)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?)", experimentId, label, agent, model, effort, workflow, version, instructions);
    }

    public List<Group> groups(long experimentId) {
        return jdbc.sql("select * from comparison_group where experiment_id = ? order by id").param(experimentId).query(GROUP).list();
    }

    public void updateGroup(long id, String label, String agent, String model, String effort) {
        jdbc.sql("update comparison_group set label = ?, agent = ?, model = ?, reasoning_effort = ? where id = ?")
                .param(label).param(agent).param(model).param(effort).param(id).update();
    }

    public Group group(long id) {
        return jdbc.sql("select * from comparison_group where id = ?").param(id).query(GROUP).single();
    }

    // ---------- runs ----------

    private static final RowMapper<Run> RUN = (rs, i) -> new Run(rs.getLong("id"), rs.getLong("experiment_id"), rs.getLong("group_id"),
            rs.getString("benchmark_id"), rs.getString("benchmark_version"), rs.getString("benchmark_hash"), rs.getInt("attempt"),
            rs.getString("status"), rs.getString("workspace_dir"), rs.getString("blind_id"), instant(rs, "created_at"),
            instant(rs, "submitted_at"), rs.getString("session_marker"), instant(rs, "session_cutoff"), instant(rs, "reset_at"));

    public long createRun(long experimentId, long groupId, String benchmarkId, String version, String hash, int attempt, String status,
            String workspaceDir, String blindId) {
        return insert("insert into run (experiment_id, group_id, benchmark_id, benchmark_version, benchmark_hash, attempt, status,"
                + " workspace_dir, blind_id, created_at, session_marker) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                experimentId, groupId, benchmarkId, version, hash, attempt, status, workspaceDir, blindId, ts(Instant.now()),
                java.util.UUID.randomUUID().toString());
    }

    public int nextAttempt(long groupId, String benchmarkId) {
        Integer max = jdbc.sql("select max(attempt) from run where group_id = ? and benchmark_id = ?").param(groupId).param(benchmarkId)
                .query(Integer.class).optional().orElse(null);
        return max == null ? 1 : max + 1;
    }

    public Optional<Run> run(long id) {
        return jdbc.sql("select * from run where id = ?").param(id).query(RUN).optional();
    }

    public Run lockRunForCollection(long id) {
        return jdbc.sql("select * from run where id = ? for update").param(id).query(RUN).single();
    }

    public void fixSessionCutoff(long id, Instant cutoff) {
        jdbc.sql("update run set session_cutoff = ? where id = ? and session_cutoff is null")
                .param(ts(cutoff)).param(id).update();
    }

    public Optional<AgentSession> agentSession(long runId) {
        return jdbc.sql("select cwd, session_id from run_agent_session where run_id = ?").param(runId)
                .query((rs, i) -> new AgentSession(rs.getString("cwd"), rs.getString("session_id"))).optional();
    }

    public void saveAgentSession(long runId, String agent, AgentSession session) {
        jdbc.sql("""
                merge into run_agent_session linked
                using (values (cast(:runId as bigint), cast(:agent as text), cast(:cwd as text), cast(:sessionId as varchar(36))))
                    incoming(run_id, agent, cwd, session_id)
                on linked.run_id = incoming.run_id
                when matched then update set cwd = incoming.cwd, session_id = incoming.session_id
                when not matched then insert (run_id, agent, cwd, session_id)
                    values (incoming.run_id, incoming.agent, incoming.cwd, incoming.session_id)
                """).param("runId", runId).param("agent", agent).param("cwd", session.cwd())
                .param("sessionId", session.sessionId(), Types.VARCHAR).update();
    }

    public void clearAgentSession(long runId) {
        jdbc.sql("delete from run_agent_session where run_id = ?").param(runId).update();
    }

    public boolean agentSessionOwnedByAnotherRun(long runId, String agent, String sessionId) {
        return jdbc.sql("""
                select run_id from collected_agent_session where agent = ? and session_id = ? and run_id <> ?
                union
                select run_id from run_agent_session where agent = ? and session_id = ? and run_id <> ?
                """).param(agent).param(sessionId).param(runId).param(agent).param(sessionId).param(runId)
                .query(Long.class).list().size() > 0;
    }

    public boolean claimCollectedAgentSession(long runId, String agent, String sessionId) {
        jdbc.sql("insert into collected_agent_session (agent, session_id, run_id) values (?, ?, ?) on conflict do nothing")
                .param(agent).param(sessionId).param(runId).update();
        return !agentSessionOwnedByAnotherRun(runId, agent, sessionId);
    }

    public List<Run> runs(long experimentId) {
        return jdbc.sql("select * from run where experiment_id = ? order by benchmark_id, group_id, attempt").param(experimentId).query(RUN).list();
    }

    public List<String> otherWorkspaces(long runId) {
        return jdbc.sql("select workspace_dir from run where id <> ?").param(runId).query(String.class).list();
    }

    /** 비교·탐색 대상 실행. 삭제 중이거나 삭제에 실패한 실행은 제외한다. */
    public List<Run> runsForBenchmark(String benchmarkId) {
        return jdbc.sql("select * from run where benchmark_id = ? and status not in ('DELETING', 'DELETE_FAILED')"
                + " order by created_at desc, id desc").param(benchmarkId).query(RUN).list();
    }

    /** 실험·비교군·회차·과제로 실행을 찾는다(과제 전환 시 비교 대상 유지). */
    public Optional<Run> runByKey(long experimentId, long groupId, int attempt, String benchmarkId) {
        return jdbc.sql("select * from run where experiment_id = ? and group_id = ? and attempt = ? and benchmark_id = ?"
                + " and status not in ('DELETING', 'DELETE_FAILED')")
                .param(experimentId).param(groupId).param(attempt).param(benchmarkId).query(RUN).optional();
    }

    public int groupCount(long experimentId) {
        return jdbc.sql("select count(*) from comparison_group where experiment_id = ?").param(experimentId).query(Integer.class).single();
    }

    /** 다른 전이(삭제·초기화)와 겹치지 않도록 상태를 조건부로 바꾼다. */
    public boolean transitionRun(long id, String status, java.util.Collection<String> allowedFrom) {
        String in = allowedFrom.stream().map(x -> "'" + x.replace("'", "") + "'").collect(java.util.stream.Collectors.joining(","));
        return jdbc.sql("update run set status = ? where id = ? and status in (" + in + ")").param(status).param(id).update() == 1;
    }

    public boolean validationRunning(long runId) {
        return jdbc.sql("select count(*) from validation where run_id = ? and status = 'RUNNING'").param(runId)
                .query(Integer.class).single() > 0;
    }

    /** 실행에 귀속된 DB 기록을 모두 지운다(실행 행은 유지). 원본 에이전트 로그와 세션 이벤트는 DB 밖이라 영향이 없다. */
    public void deleteRunRecords(long runId) {
        for (String table : List.of("user_code_evaluation", "user_evaluation", "ai_review", "validation", "collection", "run_event")) {
            jdbc.sql("delete from " + table + " where run_id = ?").param(runId).update();
        }
        jdbc.sql("delete from run_agent_session where run_id = ?").param(runId).update();
    }

    public void deleteRun(long runId) {
        deleteRunRecords(runId);
        jdbc.sql("delete from collected_agent_session where run_id = ?").param(runId).update();
        jdbc.sql("delete from run where id = ?").param(runId).update();
    }

    public void deleteExperiment(long experimentId) {
        jdbc.sql("delete from experiment where id = ?").param(experimentId).update();
    }

    /** 초기화: 수집 구간 기준을 새로 잡고 제출·수집 상태를 준비 상태로 되돌린다. */
    public void markReset(long runId, Instant at) {
        jdbc.sql("update run set status = 'PREPARED', submitted_at = null, session_cutoff = null, reset_at = ? where id = ?")
                .param(ts(at)).param(runId).update();
    }

    public void updateRunStatus(long id, String status) {
        jdbc.sql("update run set status = ? where id = ?").param(status).param(id).update();
    }

    public void markSubmitted(long id) {
        jdbc.sql("update run set status = 'SUBMITTED', submitted_at = ? where id = ?").param(ts(Instant.now())).param(id).update();
    }

    public void addEvent(long runId, String type, String detail) {
        jdbc.sql("insert into run_event (run_id, at, type, detail) values (?, ?, ?, ?)").param(runId).param(ts(Instant.now())).param(type)
                .param(detail).update();
    }

    public List<RunEvent> events(long runId) {
        return jdbc.sql("select * from run_event where run_id = ? order by at, id").param(runId)
                .query((rs, i) -> new RunEvent(rs.getLong("id"), rs.getLong("run_id"), instant(rs, "at"), rs.getString("type"),
                        rs.getString("detail")))
                .list();
    }

    // ---------- collection ----------

    private static final RowMapper<Collection> COLLECTION = (rs, i) -> new Collection(rs.getLong("id"), rs.getLong("run_id"),
            instant(rs, "collected_at"), rs.getString("status"), rs.getString("metrics_json"), rs.getString("sources_json"),
            rs.getString("snapshot_dir"));

    public long createCollection(long runId, String status, String metricsJson, String sourcesJson, String snapshotDir) {
        return insert("insert into collection (run_id, collected_at, status, metrics_json, sources_json, snapshot_dir) values (?, ?, ?, ?, ?, ?)",
                runId, ts(Instant.now()), status, metricsJson, sourcesJson, snapshotDir);
    }

    public List<Collection> collections(long runId) {
        return jdbc.sql("select * from collection where run_id = ? order by id").param(runId).query(COLLECTION).list();
    }

    public Optional<Collection> collection(long id) {
        return jdbc.sql("select * from collection where id = ?").param(id).query(COLLECTION).optional();
    }

    public Optional<Collection> latestCollection(long runId) {
        return jdbc.sql("select * from collection where run_id = ? order by id desc limit 1").param(runId).query(COLLECTION).optional();
    }

    public int collectionCount(long runId) {
        return jdbc.sql("select count(*) from collection where run_id = ?").param(runId).query(Integer.class).single();
    }

    // ---------- validation ----------

    private static final RowMapper<Validation> VALIDATION = (rs, i) -> new Validation(rs.getLong("id"), rs.getLong("run_id"),
            rs.getLong("collection_id"), instant(rs, "started_at"), instant(rs, "finished_at"), rs.getString("status"),
            rs.getString("result_json"), rs.getString("log"));

    public long createValidation(long runId, long collectionId) {
        return insert("insert into validation (run_id, collection_id, started_at, status) values (?, ?, ?, 'RUNNING')", runId, collectionId,
                ts(Instant.now()));
    }

    public void finishValidation(long id, String status, String resultJson, String log) {
        jdbc.sql("update validation set finished_at = ?, status = ?, result_json = ?, log = ? where id = ?").param(ts(Instant.now()))
                .param(status).param(resultJson).param(log).param(id).update();
    }

    public Optional<Validation> latestValidation(long runId) {
        return jdbc.sql("select * from validation where run_id = ? order by id desc limit 1").param(runId).query(VALIDATION).optional();
    }

    /** 해당 수집본을 대상으로 한 최신 검증. 다른 수집본의 검증 결과와 짝짓지 않는다. */
    public Optional<Validation> latestValidationFor(long runId, long collectionId) {
        return jdbc.sql("select * from validation where run_id = ? and collection_id = ? order by id desc limit 1").param(runId)
                .param(collectionId).query(VALIDATION).optional();
    }

    public Optional<Validation> validation(long id) {
        return jdbc.sql("select * from validation where id = ?").param(id).query(VALIDATION).optional();
    }

    public void failRunningValidations(String reason) {
        jdbc.sql("update validation set status = 'ERROR', finished_at = ?, log = ? where status = 'RUNNING'").param(ts(Instant.now()))
                .param(reason).update();
    }

    // ---------- reviews ----------

    private static final RowMapper<Review> REVIEW = (rs, i) -> new Review(rs.getLong("id"), rs.getLong("run_id"), instant(rs, "imported_at"),
            rs.getBoolean("valid"), rs.getString("errors"), rs.getString("raw_json"), rs.getString("reviewer_model"),
            rs.getString("reviewer_effort"), rs.getString("scores_json"));

    public long createReview(long runId, Long collectionId, boolean valid, String errors, String raw, String model, String effort, String scores) {
        return insert("insert into ai_review (run_id, collection_id, imported_at, valid, errors, raw_json, reviewer_model, reviewer_effort,"
                + " scores_json) values (?, ?, ?, ?, ?, ?, ?, ?, ?)", runId, collectionId, ts(Instant.now()), valid, errors, raw, model, effort,
                scores);
    }

    public List<Review> reviews(long runId) {
        return jdbc.sql("select * from ai_review where run_id = ? order by id desc").param(runId).query(REVIEW).list();
    }

    /** 해당 수집본을 평가한 최신 유효 리뷰. */
    public Optional<Review> latestValidReviewFor(long runId, long collectionId) {
        return jdbc.sql("select * from ai_review where run_id = ? and collection_id = ? and valid = true order by id desc limit 1").param(runId)
                .param(collectionId).query(REVIEW).optional();
    }

    public Optional<Review> latestValidReview(long runId) {
        return jdbc.sql("select * from ai_review where run_id = ? and valid = true order by id desc limit 1").param(runId).query(REVIEW).optional();
    }

    // ---------- user evaluations ----------

    private static final RowMapper<UserEvaluation> USER_EVAL = (rs, i) -> new UserEvaluation(rs.getLong("id"), rs.getLong("run_id"),
            instant(rs, "created_at"), rs.getInt("visual"), rs.getInt("usability"), rs.getInt("interaction"), rs.getInt("stability"),
            rs.getInt("satisfaction"), rs.getString("comment"));

    public long createUserEvaluation(long runId, int visual, int usability, int interaction, int stability, int satisfaction, String comment) {
        return insert("insert into user_evaluation (run_id, created_at, visual, usability, interaction, stability, satisfaction, comment)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?)", runId, ts(Instant.now()), visual, usability, interaction, stability, satisfaction, comment);
    }

    // ---------- user code evaluations ----------

    private static final RowMapper<UserCodeEvaluation> USER_CODE_EVAL = (rs, i) -> new UserCodeEvaluation(rs.getLong("id"),
            rs.getLong("run_id"), (Long) rs.getObject("collection_id"), instant(rs, "created_at"), rs.getInt("architecture"),
            rs.getInt("separation_of_concerns"), rs.getInt("conventions"), rs.getInt("maintainability"), rs.getInt("test_quality"),
            rs.getString("comment"));

    public long createUserCodeEvaluation(long runId, Long collectionId, int architecture, int separation, int conventions,
            int maintainability, int testQuality, String comment) {
        return insert("insert into user_code_evaluation (run_id, collection_id, created_at, architecture, separation_of_concerns,"
                + " conventions, maintainability, test_quality, comment) values (?, ?, ?, ?, ?, ?, ?, ?, ?)", runId, collectionId,
                ts(Instant.now()), architecture, separation, conventions, maintainability, testQuality, comment);
    }

    public List<UserCodeEvaluation> userCodeEvaluations(long runId) {
        return jdbc.sql("select * from user_code_evaluation where run_id = ? order by id desc").param(runId).query(USER_CODE_EVAL).list();
    }

    public List<UserEvaluation> userEvaluations(long runId) {
        return jdbc.sql("select * from user_evaluation where run_id = ? order by id desc").param(runId).query(USER_EVAL).list();
    }
}
