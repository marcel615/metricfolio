package io.metricfolio.lab.experiment;

import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.benchmark.BenchmarkCatalog;
import io.metricfolio.lab.collect.CollectionService;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Group;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.workspace.WorkspaceService;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 실험 생성·수정과 실행(작업 공간) 준비, 완료 표시와 수집을 조정한다. */
@Service
public class ExperimentService {

    public static final Set<String> AGENTS = Set.of("codex", "claude-code");

    public record GroupEdit(long groupId, String agent, String model, String reasoningEffort) {
    }

    private final LabStore store;
    private final BenchmarkCatalog catalog;
    private final WorkspaceService workspaces;
    private final CollectionService collections;
    private final RunLifecycleService lifecycle;
    private final SecureRandom random = new SecureRandom();

    public ExperimentService(LabStore store, BenchmarkCatalog catalog, WorkspaceService workspaces, CollectionService collections,
            RunLifecycleService lifecycle) {
        this.store = store;
        this.catalog = catalog;
        this.workspaces = workspaces;
        this.collections = collections;
        this.lifecycle = lifecycle;
    }

    /**
     * 실험 하나가 실행 조건 하나(비교 대상 하나)를 나타낸다. 등록된 모든 벤치마크를 포함하고, 비교군 이름은 실험 이름을 따른다.
     */
    @Transactional
    public long create(String name, String description, String agent, String model, String reasoningEffort) {
        String cleanName = requireName(name);
        validateCondition(agent, model);
        long id = store.createExperiment(cleanName, blankToNull(description));
        catalog.active().forEach(b -> store.addExperimentBenchmark(id, b.id()));
        store.createGroup(id, cleanName, agent, model.trim(), effort(reasoningEffort), null, null, null);
        return id;
    }

    /**
     * 실험 정보(이름·설명)와 실행 조건(에이전트·모델·추론 강도)을 정정한다. 기존 실행의 수집 로그·측정값·결과물·평가는 바뀌지 않고
     * 화면에 표시하는 조건 정보만 달라진다. 비교군이 하나인 실험은 비교군 이름이 실험 이름을 따른다.
     */
    @Transactional
    public void update(long experimentId, String name, String description, List<GroupEdit> edits) {
        store.experiment(experimentId).orElseThrow(() -> new NoSuchElementException("실험 없음: " + experimentId));
        String cleanName = requireName(name);
        List<Group> groups = store.groups(experimentId);
        for (GroupEdit edit : edits) {
            validateCondition(edit.agent(), edit.model());
            if (groups.stream().noneMatch(g -> g.id() == edit.groupId())) {
                throw new IllegalArgumentException("실험에 속하지 않은 실행 조건입니다");
            }
        }
        store.updateExperiment(experimentId, cleanName, blankToNull(description));
        for (GroupEdit edit : edits) {
            Group group = groups.stream().filter(g -> g.id() == edit.groupId()).findFirst().orElseThrow();
            String label = groups.size() == 1 ? cleanName : group.label();
            store.updateGroup(group.id(), label, edit.agent(), edit.model().trim(), effort(edit.reasoningEffort()));
        }
        // 수집을 시작한 실행의 작업 공간·소스 스냅샷 대상 파일은 건드리지 않는다. 아직 에이전트를 실행하지 않은 준비 상태의 실행만 맞춘다.
        for (Run run : store.runs(experimentId)) {
            if ("PREPARED".equals(run.status())) {
                Group updated = store.group(run.groupId());
                lifecycle.usable(run.id(), () -> workspaces.syncAgentSettings(Path.of(run.workspaceDir()), updated));
            }
        }
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("실험 이름을 입력하세요");
        }
        if (name.trim().length() > 100) {
            throw new IllegalArgumentException("실험 이름은 100자 이하로 입력하세요");
        }
        return name.trim();
    }

    private static void validateCondition(String agent, String model) {
        if (!AGENTS.contains(agent)) {
            throw new IllegalArgumentException("지원하지 않는 에이전트: " + agent);
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("모델을 입력하세요");
        }
        if (model.trim().length() > 200) {
            throw new IllegalArgumentException("모델은 200자 이하로 입력하세요");
        }
    }

    /** 비교군·과제의 새 반복 실행과 독립 작업 공간을 만든다. 이전 실행은 보존된다. */
    public long prepareRun(long experimentId, long groupId, String benchmarkId) {
        return lifecycle.experimentExclusive(experimentId, () -> prepare(experimentId, groupId, benchmarkId));
    }

    private long prepare(long experimentId, long groupId, String benchmarkId) {
        store.experiment(experimentId).orElseThrow(() -> new NoSuchElementException("실험 없음: " + experimentId));
        Group group = store.group(groupId);
        if (group.experimentId() != experimentId || !store.experimentBenchmarks(experimentId).contains(benchmarkId)) {
            throw new IllegalArgumentException("실험에 포함되지 않은 비교군 또는 벤치마크입니다");
        }
        Benchmark benchmark = catalog.get(benchmarkId);
        int attempt = store.nextAttempt(groupId, benchmarkId);
        Path dir = workspaces.workspaceDir(experimentId, benchmarkId, groupId, attempt);
        byte[] bytes = new byte[5];
        random.nextBytes(bytes);
        String blind = "S-" + HexFormat.of().formatHex(bytes).toUpperCase();
        long runId = store.createRun(experimentId, groupId, benchmarkId, benchmark.version(), benchmark.hash(), attempt, "PREPARING",
                dir.toString(), blind);
        try {
            workspaces.prepare(dir, runId, benchmark, group);
            store.updateRunStatus(runId, "PREPARED");
            store.addEvent(runId, "PREPARED", "작업 공간 준비 완료");
        } catch (RuntimeException e) {
            store.updateRunStatus(runId, "PREPARE_FAILED");
            store.addEvent(runId, "PREPARE_FAILED", e.getMessage());
            throw e;
        }
        return runId;
    }

    /** 사용자가 외부 에이전트 수행 완료를 표시하면 결과를 수집한다. */
    public long submitAndCollect(long runId) {
        return lifecycle.usable(runId, () -> {
            Run run = store.run(runId).orElseThrow();
            store.markSubmitted(runId);
            store.addEvent(runId, "SUBMITTED", "과제 수행 완료 표시");
            return collections.collect(store.run(runId).orElseThrow(), store.group(run.groupId()));
        });
    }

    public long recollect(long runId) {
        return lifecycle.usable(runId, () -> {
            Run run = store.run(runId).orElseThrow();
            return collections.collect(run, store.group(run.groupId()));
        });
    }

    public void prepareDelegationSettings(long runId) {
        Run run = store.run(runId).orElseThrow();
        workspaces.prepareDelegationSettings(Path.of(run.workspaceDir()));
    }

    private static String effort(String s) {
        String value = blankToNull(s);
        if (value != null && value.length() > 50) {
            throw new IllegalArgumentException("추론 강도는 50자 이하로 입력하세요");
        }
        return value;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
