package io.metricfolio.lab.web;

import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.preview.PreviewService;
import io.metricfolio.lab.store.Records.Collection;
import io.metricfolio.lab.store.Records.Experiment;
import io.metricfolio.lab.store.Records.Group;
import io.metricfolio.lab.store.Records.Review;
import io.metricfolio.lab.store.Records.Run;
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
        PreviewService.State preview) {

    public String label() {
        return experiment.name() + " · " + group.label() + " · #" + run.attempt();
    }

    public boolean validationRunning() {
        return validation != null && "RUNNING".equals(validation.status());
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
