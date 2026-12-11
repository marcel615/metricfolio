package io.metricfolio.lab.validation;

import io.metricfolio.lab.LabProperties;
import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.benchmark.BenchmarkCatalog;
import io.metricfolio.lab.collect.CollectionService;
import io.metricfolio.lab.docker.DockerCli;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Collection;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.support.Files2;
import io.metricfolio.lab.support.Json;
import jakarta.annotation.PostConstruct;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * 수집된 소스 스냅샷에 과제별 공통 검증을 Docker 컨테이너에서 실행한다. 모든 비교군은 같은 도구 이미지,
 * 같은 공통 테스트와 같은 단계로 검증된다.
 */
@Service
public class ValidationService {

    private static final Logger LOG = LoggerFactory.getLogger(ValidationService.class);
    static final String RESULT_MARKER = "MF_VALIDATION_RESULT ";

    private final LabProperties properties;
    private final LabStore store;
    private final BenchmarkCatalog catalog;
    private final CollectionService collections;
    private final DockerCli docker;

    public ValidationService(LabProperties properties, LabStore store, BenchmarkCatalog catalog, CollectionService collections,
            DockerCli docker) {
        this.properties = properties;
        this.store = store;
        this.catalog = catalog;
        this.collections = collections;
        this.docker = docker;
    }

    @PostConstruct
    void recoverInterrupted() {
        store.failRunningValidations("플랫폼 재시작으로 중단된 검증");
        // 중단으로 남은 검증 컨테이너를 정리한다(Docker를 쓸 수 없는 환경에서는 건너뜀).
        try {
            if (docker.available()) {
                var listed = docker.run(30, "ps", "-aq", "--filter", "label=metricfolio.validation");
                for (String id : listed.output().split("\\s+")) {
                    if (!id.isBlank()) {
                        docker.run(60, "rm", "-f", id);
                    }
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("남은 검증 컨테이너 정리 실패: {}", e.getMessage());
        }
    }

    /** 검증 레코드를 만들고 비동기 실행을 위해 ID를 반환한다. */
    public long create(Run run) {
        Collection collection = store.latestCollection(run.id()).orElseThrow(() -> new IllegalStateException("먼저 결과를 수집하세요"));
        long id = store.createValidation(run.id(), collection.id());
        store.addEvent(run.id(), "VALIDATION_STARTED", "검증 #" + id);
        return id;
    }

    @Async("validationExecutor")
    public void execute(long validationId) {
        var validation = store.validation(validationId).orElseThrow();
        Run run = store.run(validation.runId()).orElseThrow();
        Benchmark benchmark = catalog.get(run.benchmarkId());
        String container = "mf-validate-" + validationId;
        StringBuilder log = new StringBuilder();
        try {
            // 생성 시점에 기록한 수집본을 검증한다(대기 중 재수집되어도 기록과 실제 대상이 일치).
            Collection collection = store.collection(validation.collectionId()).orElseThrow();
            String image = ensureToolchain(benchmark.toolchain(), log);
            Path ctx = collections.runDir(run.id()).resolve("validation-" + validationId);
            Files2.copyTree(Path.of(collection.snapshotDir()), ctx.resolve("src"), Files2::notBuildOutput);
            Files2.copyTree(benchmark.validationDir(), ctx.resolve("common"), r -> true);
            Path data = benchmark.starterDir().resolve("src/main/resources/data");
            if (Files.isDirectory(data)) {
                Files2.copyTree(data, ctx.resolve("common/data"), r -> true);
            }
            Files.copy(benchmark.validationDir().resolve("validate.mjs"), ctx.resolve("validate.mjs"));
            Path tc = catalog.toolchainsDir();
            try (var libs = Files.list(tc)) {
                for (Path lib : libs.filter(f -> Files.isRegularFile(f) && f.getFileName().toString().endsWith(".mjs")).toList()) {
                    Files.copy(lib, ctx.resolve(lib.getFileName().toString()));
                }
            }

            docker.run(60, "rm", "-f", container);
            var created = docker.run(120, "create", "--name", container, "--label", "metricfolio.validation=" + validationId,
                    "--memory", "6g", "-v", "metricfolio-cache-m2:/root/.m2", "-v", "metricfolio-cache-npm:/root/.npm",
                    "-w", "/work", image, "node", "/work/validate.mjs");
            log.append("$ docker create\n").append(created.tail(2000)).append('\n');
            if (!created.ok()) {
                throw new IllegalStateException("검증 컨테이너 생성 실패");
            }
            var copied = docker.run(600, "cp", ctx.toString() + "/.", container + ":/work");
            if (!copied.ok()) {
                log.append(copied.tail(2000));
                throw new IllegalStateException("검증 자료 복사 실패");
            }
            var ran = docker.run(properties.validationTimeoutMinutes() * 60L, "start", "-a", container);
            log.append("$ docker start -a ").append(container).append(ran.timedOut() ? " (시간 초과)" : "").append('\n')
                    .append(ran.tail(60_000));
            String resultLine = ran.output().lines().filter(l -> l.startsWith(RESULT_MARKER)).reduce((a, b) -> b).orElse(null);
            if (resultLine == null) {
                store.finishValidation(validationId, "ERROR", null, log.toString());
                store.addEvent(run.id(), "VALIDATION_ERROR", "검증 결과 없음");
                return;
            }
            Map<String, Object> result = Json.map(resultLine.substring(RESULT_MARKER.length()));
            result.put("summary", ValidationSummary.compute(benchmark, result));
            result.put("benchmarkVersion", benchmark.version());
            result.put("benchmarkHash", benchmark.hash());
            result.put("toolchainImage", image);
            store.finishValidation(validationId, "COMPLETED", Json.write(result), log.toString());
            store.addEvent(run.id(), "VALIDATION_COMPLETED", "검증 #" + validationId);
        } catch (Exception e) {
            LOG.warn("validation {} failed", validationId, e);
            log.append("\n[metricfolio] ").append(e.getMessage());
            store.finishValidation(validationId, "ERROR", null, log.toString());
            store.addEvent(run.id(), "VALIDATION_ERROR", e.getMessage());
        } finally {
            docker.run(60, "rm", "-f", container);
        }
    }

    /** 과제 도구 이미지는 Dockerfile 해시로 태그해 같은 조건을 재사용한다. */
    private String ensureToolchain(String name, StringBuilder log) {
        Path dir = catalog.toolchainsDir().resolve(name);
        String tag = "metricfolio-toolchain-" + name + ":" + Files2.sha256(dir.resolve("Dockerfile")).substring(0, 12);
        if (!docker.imageExists(tag)) {
            var built = docker.run(1800, "build", "-t", tag, dir.toString());
            log.append("$ docker build ").append(tag).append('\n').append(built.tail(4000)).append('\n');
            if (!built.ok()) {
                throw new IllegalStateException("도구 이미지 빌드 실패: " + tag);
            }
        }
        return tag;
    }
}
