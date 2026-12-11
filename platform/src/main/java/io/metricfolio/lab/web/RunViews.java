package io.metricfolio.lab.web;

import io.metricfolio.lab.LabProperties;
import io.metricfolio.lab.benchmark.BenchmarkCatalog;
import io.metricfolio.lab.preview.PreviewService;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Collection;
import io.metricfolio.lab.store.Records.Review;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.store.Records.UserCodeEvaluation;
import io.metricfolio.lab.store.Records.UserEvaluation;
import io.metricfolio.lab.store.Records.Validation;
import io.metricfolio.lab.support.Json;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Component;

/** 실행 화면 모델 조립. */
@Component
public class RunViews {

    private final LabStore store;
    private final BenchmarkCatalog catalog;
    private final PreviewService previews;
    private final LabProperties properties;

    public RunViews(LabStore store, BenchmarkCatalog catalog, PreviewService previews, LabProperties properties) {
        this.store = store;
        this.catalog = catalog;
        this.previews = previews;
        this.properties = properties;
    }

    public RunView view(long runId) {
        Run run = store.run(runId).orElseThrow(() -> new NoSuchElementException("실행 없음: " + runId));
        return view(run);
    }

    public RunView view(Run run) {
        Collection collection = store.latestCollection(run.id()).orElse(null);
        // 현재 수집본을 검증한 결과만 표시한다. 재수집 후에는 다시 검증할 때까지 미검증이다.
        Validation validation = collection == null ? null : store.latestValidationFor(run.id(), collection.id()).orElse(null);
        Map<String, Object> validationResult = validation == null || validation.resultJson() == null ? null : Json.map(validation.resultJson());
        Review review = collection == null ? null : store.latestValidReviewFor(run.id(), collection.id()).orElse(null);
        // 재수집 전 수집본의 검증이 아직 실행 중이면 진행 표시는 유지한다.
        boolean validating = store.latestValidation(run.id()).map(x -> "RUNNING".equals(x.status())).orElse(false);
        List<UserEvaluation> evaluations = store.userEvaluations(run.id());
        List<UserCodeEvaluation> codeEvaluations = store.userCodeEvaluations(run.id());
        return new RunView(run,
                store.experiment(run.experimentId()).orElseThrow(),
                store.group(run.groupId()),
                catalog.get(run.benchmarkId()),
                properties.toHostPath(Path.of(run.workspaceDir())),
                collection,
                collection == null ? null : Json.map(collection.metricsJson()),
                collection == null ? List.of() : Json.list(collection.sourcesJson()),
                validation,
                validationResult,
                review,
                review == null ? null : Json.map(review.scoresJson()),
                store.reviews(run.id()),
                evaluations.isEmpty() ? null : evaluations.get(0),
                evaluations,
                previews.state(run.id()).orElse(null),
                validating,
                codeEvaluations.isEmpty() ? null : codeEvaluations.get(0),
                codeEvaluations,
                store.groupCount(run.experimentId()) == 1);
    }
}
