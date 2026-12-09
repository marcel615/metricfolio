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
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 실험·비교군 생성과 실행(작업 공간) 준비, 완료 표시와 수집을 조정한다. */
@Service
public class ExperimentService {

    public static final Set<String> AGENTS = Set.of("codex", "claude-code");

    public record GroupInput(String label, String agent, String model, String reasoningEffort, String workflow, String workflowVersion,
            String instructions) {
    }

    private final LabStore store;
    private final BenchmarkCatalog catalog;
    private final WorkspaceService workspaces;
    private final CollectionService collections;
    private final SecureRandom random = new SecureRandom();

    public ExperimentService(LabStore store, BenchmarkCatalog catalog, WorkspaceService workspaces, CollectionService collections) {
        this.store = store;
        this.catalog = catalog;
        this.workspaces = workspaces;
        this.collections = collections;
    }

    @Transactional
    public long create(String name, String description, List<String> benchmarkIds, List<GroupInput> groups) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("실험 이름을 입력하세요");
        }
        if (benchmarkIds == null || benchmarkIds.isEmpty()) {
            throw new IllegalArgumentException("벤치마크를 하나 이상 선택하세요");
        }
        List<GroupInput> filled = groups.stream().filter(g -> g.label() != null && !g.label().isBlank()).toList();
        if (filled.isEmpty()) {
            throw new IllegalArgumentException("비교군을 하나 이상 입력하세요");
        }
        Set<String> labels = new HashSet<>();
        for (GroupInput g : filled) {
            if (!labels.add(g.label().trim())) {
                throw new IllegalArgumentException("비교군 이름이 중복됩니다: " + g.label());
            }
            if (!AGENTS.contains(g.agent())) {
                throw new IllegalArgumentException("지원하지 않는 에이전트: " + g.agent());
            }
            if (g.model() == null || g.model().isBlank()) {
                throw new IllegalArgumentException("비교군 " + g.label() + "의 모델을 입력하세요");
            }
        }
        for (String id : benchmarkIds) {
            catalog.get(id);
        }
        long id = store.createExperiment(name.trim(), blankToNull(description));
        benchmarkIds.stream().distinct().forEach(b -> store.addExperimentBenchmark(id, b));
        for (GroupInput g : filled) {
            store.createGroup(id, g.label().trim(), g.agent(), g.model().trim(), blankToNull(g.reasoningEffort()), blankToNull(g.workflow()),
                    blankToNull(g.workflowVersion()), blankToNull(g.instructions()));
        }
        return id;
    }

    /** 비교군·과제의 새 반복 실행과 독립 작업 공간을 만든다. 이전 실행은 보존된다. */
    public long prepareRun(long experimentId, long groupId, String benchmarkId) {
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
        Run run = store.run(runId).orElseThrow();
        store.markSubmitted(runId);
        store.addEvent(runId, "SUBMITTED", "과제 수행 완료 표시");
        return collections.collect(store.run(runId).orElseThrow(), store.group(run.groupId()));
    }

    public long recollect(long runId) {
        Run run = store.run(runId).orElseThrow();
        return collections.collect(run, store.group(run.groupId()));
    }

    public void prepareDelegationSettings(long runId) {
        Run run = store.run(runId).orElseThrow();
        workspaces.prepareDelegationSettings(Path.of(run.workspaceDir()));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
