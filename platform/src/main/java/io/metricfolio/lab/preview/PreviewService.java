package io.metricfolio.lab.preview;

import io.metricfolio.lab.LabProperties;
import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.benchmark.BenchmarkCatalog;
import io.metricfolio.lab.collect.CollectionService;
import io.metricfolio.lab.docker.DockerCli;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Collection;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.support.Files2;
import jakarta.annotation.PostConstruct;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * 실행 결과물을 독립 Docker 컨테이너로 실행한다. 이미지에는 수집된 소스 스냅샷과 벤치마크 원본 Dockerfile을 사용하며,
 * 포트는 호스트 루프백(127.0.0.1)에만 공개하고 사용자에게는 http://localhost:&lt;포트&gt;로 안내한다.
 */
@Service
public class PreviewService {

    public enum Status { BUILDING, STARTING, RUNNING, FAILED, STOPPED }

    public record State(long runId, Status status, Integer port, String url, String message, Instant updatedAt) {
    }

    private static final Pattern PORT = Pattern.compile("127\\.0\\.0\\.1:(\\d+)->");

    private final LabProperties properties;
    private final LabStore store;
    private final BenchmarkCatalog catalog;
    private final CollectionService collections;
    private final DockerCli docker;
    private final Map<Long, State> states = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public PreviewService(LabProperties properties, LabStore store, BenchmarkCatalog catalog, CollectionService collections, DockerCli docker) {
        this.properties = properties;
        this.store = store;
        this.catalog = catalog;
        this.collections = collections;
        this.docker = docker;
    }

    /** 플랫폼 재시작 후 실행 중인 결과물 컨테이너를 복구한다. */
    @PostConstruct
    void recover() {
        try {
            var ps = docker.run(20, "ps", "--filter", "label=metricfolio.preview", "--format", "{{.Label \"metricfolio.preview\"}} {{.Ports}}");
            if (!ps.ok()) {
                return;
            }
            ps.output().lines().forEach(line -> {
                String[] parts = line.split(" ", 2);
                Matcher m = PORT.matcher(parts.length > 1 ? parts[1] : "");
                if (parts[0].matches("\\d+") && m.find()) {
                    int port = Integer.parseInt(m.group(1));
                    states.put(Long.parseLong(parts[0]), new State(Long.parseLong(parts[0]), Status.RUNNING, port, url(port), "복구됨", Instant.now()));
                }
            });
        } catch (RuntimeException ignored) {
            // Docker를 사용할 수 없으면 미리보기 없이 시작한다.
        }
    }

    public Optional<State> state(long runId) {
        return Optional.ofNullable(states.get(runId));
    }

    public synchronized void markBuilding(long runId) {
        State current = states.get(runId);
        if (current != null && (current.status() == Status.BUILDING || current.status() == Status.STARTING)) {
            throw new IllegalStateException("이미 준비 중입니다");
        }
        states.put(runId, new State(runId, Status.BUILDING, null, null, "이미지 빌드 중", Instant.now()));
    }

    @Async
    public void start(long runId) {
        Run run = store.run(runId).orElseThrow();
        Benchmark benchmark = catalog.get(run.benchmarkId());
        String name = containerName(runId);
        try {
            Collection collection = store.latestCollection(runId).orElseThrow(() -> new IllegalStateException("수집된 결과 없음"));
            Path ctx = collections.runDir(runId).resolve("preview-ctx");
            Files2.deleteTree(ctx);
            Files2.copyTree(Path.of(collection.snapshotDir()), ctx, Files2::notBuildOutput);
            Files.copy(benchmark.starterDir().resolve("Dockerfile"), ctx.resolve("Dockerfile"), StandardCopyOption.REPLACE_EXISTING);
            String image = "metricfolio-run" + runId + ":c" + collection.id();
            var built = docker.run(1800, "build", "-t", image, ctx.toString());
            if (!built.ok()) {
                fail(runId, "빌드 실패: " + built.tail(1500));
                return;
            }
            docker.run(60, "rm", "-f", name);
            int port = reservePort(runId);
            var args = new java.util.ArrayList<>(java.util.List.of("run", "-d", "--name", name, "--label", "metricfolio.preview=" + runId,
                    "--memory", "2g", "-p", "127.0.0.1:" + port + ":" + benchmark.runtimePort()));
            if (properties.hasDockerNetwork()) {
                args.addAll(java.util.List.of("--network", properties.dockerNetwork()));
            }
            args.add(image);
            var ran = docker.run(120, args.toArray(String[]::new));
            if (!ran.ok()) {
                fail(runId, "실행 실패: " + ran.tail(1500));
                return;
            }
            String probe = properties.hasDockerNetwork() ? "http://" + name + ":" + benchmark.runtimePort() + "/" : url(port) + "/";
            Instant until = Instant.now().plusSeconds(180);
            while (Instant.now().isBefore(until)) {
                if (respond(probe)) {
                    states.put(runId, new State(runId, Status.RUNNING, port, url(port), "실행 중", Instant.now()));
                    store.addEvent(runId, "PREVIEW_RUNNING", url(port));
                    return;
                }
                var inspect = docker.run(20, "inspect", "-f", "{{.State.Running}}", name);
                if (inspect.ok() && inspect.output().trim().equals("false")) {
                    fail(runId, "컨테이너 종료: " + docker.run(30, "logs", "--tail", "60", name).tail(2000));
                    return;
                }
                Thread.sleep(1500);
            }
            fail(runId, "응답 대기 시간 초과: " + docker.run(30, "logs", "--tail", "60", name).tail(2000));
        } catch (Exception e) {
            fail(runId, e.getMessage());
        }
    }

    public void stop(long runId) {
        docker.run(60, "rm", "-f", containerName(runId));
        states.put(runId, new State(runId, Status.STOPPED, null, null, "중지됨", Instant.now()));
    }

    private void fail(long runId, String message) {
        states.put(runId, new State(runId, Status.FAILED, null, null, message, Instant.now()));
        store.addEvent(runId, "PREVIEW_FAILED", message.length() > 500 ? message.substring(0, 500) : message);
    }

    private boolean respond(String url) {
        try {
            var res = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
            return res.statusCode() < 500;
        } catch (Exception e) {
            return false;
        }
    }

    /** 포트 선택과 STARTING 기록을 한 번에 해 두 실행이 같은 포트를 받지 않게 한다. */
    private synchronized int reservePort(long runId) {
        for (int p = properties.previewPortStart(); p <= properties.previewPortEnd(); p++) {
            int port = p;
            boolean used = states.values().stream().anyMatch(s -> s.runId() != runId && s.port() != null && s.port() == port
                    && (s.status() == Status.RUNNING || s.status() == Status.STARTING));
            if (!used) {
                states.put(runId, new State(runId, Status.STARTING, port, url(port), "컨테이너 시작 중", Instant.now()));
                return port;
            }
        }
        throw new IllegalStateException("사용 가능한 미리보기 포트가 없습니다");
    }

    private String url(int port) {
        return "http://" + properties.publicHost() + ":" + port;
    }

    static String containerName(long runId) {
        return "metricfolio-preview-run" + runId;
    }
}
