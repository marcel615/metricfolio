package io.metricfolio.lab.web;

import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.preview.PreviewService;
import io.metricfolio.lab.store.Records.Collection;
import io.metricfolio.lab.store.Records.Experiment;
import io.metricfolio.lab.store.Records.Group;
import io.metricfolio.lab.store.Records.Review;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.store.Records.UserCodeEvaluation;
import io.metricfolio.lab.store.Records.UserEvaluation;
import io.metricfolio.lab.store.Records.Validation;
import java.util.List;
import java.util.Map;

/** 화면용 실행 묶음. 측정·검증·리뷰·사용자 평가를 서로 합산하지 않고 구분해 보관한다. */
public record RunView(
        Run run,
        Experiment experiment,
        Group group,
        Benchmark benchmark,
        String workspaceHostPath,
        Collection collection,
        Map<String, Object> metrics,
        List<Object> sources,
        Validation validation,
        Map<String, Object> validationResult,
        Review review,
        Map<String, Object> reviewScores,
        List<Review> reviews,
        UserEvaluation userEvaluation,
        List<UserEvaluation> userEvaluations,
        PreviewService.State preview,
        boolean validating,
        UserCodeEvaluation codeEvaluation,
        List<UserCodeEvaluation> codeEvaluations,
        boolean singleCondition) {

    /** 비교군이 하나뿐인 실험(신규 방식)은 실험 이름이 비교 대상 이름이다. 기존 복수 비교군 실험은 비교군 이름을 함께 표시한다. */
    public String conditionName() {
        return singleCondition ? experiment.name() : group.label();
    }

    public String label() {
        return singleCondition ? experiment.name() + " · #" + run.attempt()
                : experiment.name() + " · " + group.label() + " · #" + run.attempt();
    }

    /** 과제를 바꿔도 같은 실험·비교군·회차를 찾기 위한 선택 기준. */
    public String selectionKey() {
        return run.experimentId() + "-" + run.groupId() + "-" + run.attempt();
    }

    /** 코드 품질 평가가 현재 수집본이 아닌 이전 수집본을 대상으로 한 것인지. */
    public boolean codeEvaluationStale() {
        return codeEvaluation != null && collection != null && !java.util.Objects.equals(codeEvaluation.collectionId(), collection.id());
    }

    public boolean validationRunning() {
        return validating;
    }

    public boolean previewBusy() {
        return preview != null && (preview.status() == PreviewService.Status.BUILDING || preview.status() == PreviewService.Status.STARTING);
    }

    public boolean previewRunning() {
        return preview != null && preview.status() == PreviewService.Status.RUNNING;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> summary() {
        return validationResult == null ? null : (Map<String, Object>) validationResult.get("summary");
    }
}
