package io.metricfolio.lab.experiment;

import io.metricfolio.lab.LabProperties;
import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.benchmark.BenchmarkCatalog;
import io.metricfolio.lab.collect.CollectionService;
import io.metricfolio.lab.preview.PreviewService;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.support.Files2;
import io.metricfolio.lab.workspace.WorkspaceService;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 실행·실험 삭제와 개별 실행 초기화. 삭제 대상은 플랫폼이 관리하는 자료(DB 기록, 작업 공간, 수집 자료, 결과물 컨테이너·이미지)로 한정하며
 * Codex·Claude Code 원본 세션 로그, 세션 이벤트 폴더, 외부 에이전트 실행 디렉터리, 공통 벤치마크 자료는 건드리지 않는다.
 *
 * <p>순서: 실행 잠금 → 진행 중 작업 확인 → 상태 표시(삭제 중/초기화 중) → 컨테이너 → 파일 → DB. 중간에 실패하면 실행 행을 삭제·초기화
 * 실패 상태로 남겨 성공으로 보이지 않게 하고, 같은 요청을 다시 실행하면 남은 정리를 이어서 수행한다(각 단계는 멱등).
 */
@Service
public class RunLifecycleService {

    private static final Logger LOG = LoggerFactory.getLogger(RunLifecycleService.class);
    /** 수집·검증·미리보기 등 일반 작업을 막는 상태. */
    private static final Set<String> BLOCKED = Set.of("DELETING", "DELETE_FAILED", "RESETTING", "RESET_FAILED", "PREPARING");

    private final LabStore store;
    private final LabProperties properties;
    private final BenchmarkCatalog catalog;
    private final WorkspaceService workspaces;
    private final CollectionService collections;
    private final PreviewService previews;
    private final RunLocks locks;
    private final TransactionTemplate tx;

    public RunLifecycleService(LabStore store, LabProperties properties, BenchmarkCatalog catalog, WorkspaceService workspaces,
            CollectionService collections, PreviewService previews, RunLocks locks, TransactionTemplate tx) {
        this.store = store;
        this.properties = properties;
        this.catalog = catalog;
        this.workspaces = workspaces;
        this.collections = collections;
        this.previews = previews;
        this.locks = locks;
        this.tx = tx;
    }

    /** 삭제·초기화와 겹치지 않는 일반 실행 작업(수집·검증 시작 등)을 실행 잠금 안에서 수행한다. */
    @jakarta.annotation.PostConstruct
    void recoverInterruptedPreparations() {
        int recovered = store.failInterruptedPreparations();
        if (recovered > 0) {
            LOG.warn("플랫폼 재시작으로 중단된 작업 공간 준비 {}건을 준비 실패로 표시했습니다. 삭제하거나 초기화하세요.", recovered);
        }
    }

    public <T> T usable(long runId, Supplier<T> action) {
        return locks.exclusive(runId, () -> {
            Run run = store.run(runId).orElseThrow(() -> new NoSuchElementException("실행 없음: " + runId));
            if (BLOCKED.contains(run.status())) {
                throw new IllegalStateException("삭제·초기화 중이거나 실패한 실행이어서 이 작업을 할 수 없습니다. 삭제 또는 초기화를 다시 실행해 정리하세요.");
            }
            return action.get();
        });
    }

    public void usable(long runId, Runnable action) {
        usable(runId, () -> {
            action.run();
            return null;
        });
    }

    public <T> T experimentExclusive(long experimentId, Supplier<T> action) {
        return locks.exclusive(-experimentId, action);
    }

    /** 삭제 전 확인 화면에 보여 줄 영향 범위. */
    public record Impact(int runs, int collections, int evaluations, boolean previewActive) {
    }

    public Impact impact(List<Run> runs) {
        int collectionsCount = 0;
        int evaluations = 0;
        boolean preview = false;
        for (Run run : runs) {
            collectionsCount += store.collectionCount(run.id());
            evaluations += store.userEvaluations(run.id()).size() + store.userCodeEvaluations(run.id()).size()
                    + (int) store.reviews(run.id()).stream().filter(r -> r.valid()).count();
            preview |= previews.state(run.id()).filter(s -> s.status() == PreviewService.Status.RUNNING).isPresent();
        }
        return new Impact(runs.size(), collectionsCount, evaluations, preview);
    }

    // ---------- delete ----------

    public void deleteRun(long runId) {
        locks.exclusive(runId, () -> deleteLocked(runId));
    }

    private void deleteLocked(long runId) {
        Run run = store.run(runId).orElseThrow(() -> new NoSuchElementException("실행 없음: " + runId));
        assertIdle(run);
        store.updateRunStatus(runId, "DELETING");
        try {
            previews.remove(runId);
            deleteRunData(run);
            workspaces.deleteWorkspace(run.experimentId(), run.benchmarkId(), run.groupId(), run.attempt(), run.workspaceDir());
            tx.executeWithoutResult(status -> store.deleteRun(runId));
        } catch (RuntimeException e) {
            fail(runId, "DELETE_FAILED", "삭제하지 못했습니다", e);
        }
    }

    /** 실험 전체 삭제. 먼저 모든 실행이 삭제 가능한지 확인하고, 실행을 하나씩 정리한 뒤 실험 기록을 지운다. */
    public void deleteExperiment(long experimentId) {
        experimentExclusive(experimentId, () -> {
            store.experiment(experimentId).orElseThrow(() -> new NoSuchElementException("실험 없음: " + experimentId));
            List<Run> runs = store.runs(experimentId);
            runs.forEach(this::assertIdle);
            for (Run run : runs) {
                deleteRun(run.id());
            }
            tx.executeWithoutResult(status -> store.deleteExperiment(experimentId));
            try {
                workspaces.deleteExperimentDirIfEmpty(experimentId);
            } catch (RuntimeException e) {
                // 실험 기록과 모든 실행 자료는 이미 지웠다. 빈 폴더만 남은 것이므로 삭제 성공을 뒤집지 않는다.
                LOG.warn("실험 {}의 빈 작업 공간 폴더를 정리하지 못했습니다: {}", experimentId, e.getMessage());
            }
            return null;
        });
    }

    // ---------- reset ----------

    public void resetRun(long runId) {
        locks.exclusive(runId, () -> resetLocked(runId));
    }

    private void resetLocked(long runId) {
        Run run = store.run(runId).orElseThrow(() -> new NoSuchElementException("실행 없음: " + runId));
        assertIdle(run);
        if ("DELETING".equals(run.status()) || "DELETE_FAILED".equals(run.status())) {
            throw new IllegalStateException("삭제 중인 실행은 초기화할 수 없습니다. 삭제를 다시 실행하세요.");
        }
        Benchmark benchmark = catalog.get(run.benchmarkId());
        if (!benchmark.hash().equals(run.benchmarkHash())) {
            throw new IllegalStateException("실행을 준비한 뒤 과제 정의가 바뀌어 같은 조건으로 초기화할 수 없습니다. 새 실행을 준비하세요.");
        }
        var group = store.group(run.groupId());
        store.updateRunStatus(runId, "RESETTING");
        try {
            previews.remove(runId);
            tx.executeWithoutResult(status -> store.deleteRunRecords(runId));
            deleteRunData(run);
            workspaces.deleteWorkspace(run.experimentId(), run.benchmarkId(), run.groupId(), run.attempt(), run.workspaceDir());
            workspaces.prepare(Path.of(run.workspaceDir()), runId, benchmark, group);
            tx.executeWithoutResult(status -> {
                store.markReset(runId, Instant.now());
                store.addEvent(runId, "RESET", "초기 작업 공간으로 복원");
            });
        } catch (RuntimeException e) {
            fail(runId, "RESET_FAILED", "초기화하지 못했습니다", e);
        }
    }

    // ---------- helpers ----------

    private void assertIdle(Run run) {
        if (store.validationRunning(run.id())) {
            throw new IllegalStateException("공통 검증이 실행 중이어서 지금은 변경할 수 없습니다. 검증이 끝난 뒤 다시 시도하세요.");
        }
        if (previews.busy(run.id())) {
            throw new IllegalStateException("결과물 컨테이너를 준비 중이어서 지금은 변경할 수 없습니다. 준비가 끝난 뒤 다시 시도하세요.");
        }
        if ("PREPARING".equals(run.status())) {
            throw new IllegalStateException("작업 공간을 준비 중이어서 지금은 변경할 수 없습니다.");
        }
    }

    /** 이 실행의 수집 자료 폴더(runs/run{id})를 지운다. 경로가 플랫폼의 수집 폴더가 아니면 거절한다. */
    private void deleteRunData(Run run) {
        Path dir = collections.runDir(run.id()).toAbsolutePath().normalize();
        Path root = properties.homePath().resolve("runs").toAbsolutePath().normalize();
        if (!dir.startsWith(root) || dir.equals(root)) {
            throw new IllegalStateException("플랫폼의 수집 폴더가 아니어서 삭제하지 않았습니다: " + dir);
        }
        Files2.deleteTree(dir);
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("수집 자료를 완전히 지우지 못했습니다: " + dir);
        }
    }

    private void fail(long runId, String status, String prefix, RuntimeException cause) {
        String reason = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        LOG.warn("Run {} {}: {}", runId, status, reason, cause);
        store.updateRunStatus(runId, status);
        store.addEvent(runId, status, reason.length() > 500 ? reason.substring(0, 500) : reason);
        throw new IllegalStateException(prefix + ": " + reason + " 같은 작업을 다시 실행하면 남은 정리를 이어서 수행합니다.", cause);
    }
}
