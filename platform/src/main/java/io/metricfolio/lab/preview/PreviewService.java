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
            removeOldImages(runId, image);
            if (properties.hasDockerNetwork()) {
                ensureNetwork(properties.dockerNetwork());
            }
            int port = reservePort(runId);
            var args = new java.util.ArrayList<>(java.util.List.of("run", "-d", "--name", name, "--label", "metricfolio.preview=" + runId,
                    "--memory", "2g", "-p", "127.0.0.1:" + port + ":" + benchmark.runtimePort()));
            if (properties.hasDockerNetwork()) {
                args.addAll(java.util.List.of("--network", properties.dockerNetwork()));
            }
            args.add(image);
            var ran = docker.run(120, args.toArray(String[]::new));
            if (!ran.ok()) {
                docker.run(60, "rm", "-f", name);
                fail(runId, "실행 실패: " + ran.tail(1500));
                return;
            }
            Instant until = Instant.now().plusSeconds(180);
            while (Instant.now().isBefore(until)) {
                if (ready(name, port, benchmark.runtimePort())) {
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
            docker.run(60, "rm", "-f", name);
        } catch (Exception e) {
            // 상태를 먼저 실패로 기록해 재시도가 막히지 않게 하고, 정리 실패(예: Docker 자체 오류)는 무시한다.
            fail(runId, String.valueOf(e.getMessage()));
            try {
                docker.run(60, "rm", "-f", name);
            } catch (RuntimeException ignored) {
                // Docker를 사용할 수 없으면 남은 컨테이너는 다음 시작 시 같은 이름으로 정리된다.
            }
        }
    }

    /** 결과물 전용 네트워크. 플랫폼은 이 네트워크에 연결하지 않아 결과물 코드가 앱을 직접 호출할 수 없다. */
    private void ensureNetwork(String network) {
        if (!docker.run(20, "network", "inspect", network).ok()) {
            docker.run(30, "network", "create", network);
        }
    }

    /**
     * 준비 확인. 네트워크를 분리한 경우 결과물 컨테이너의 네트워크 이름공간에 잠깐 붙는 확인용 컨테이너로 포트 열림을 본다.
     * 그렇지 않으면 공개 포트로 직접 확인한다(플랫폼을 호스트에서 실행하는 개발 환경).
     */
    private boolean ready(String container, int hostPort, int containerPort) {
        if (properties.hasDockerNetwork()) {
            return docker.run(30, "run", "--rm", "--network", "container:" + container, PROBE_IMAGE, "nc", "-z", "-w", "2", "127.0.0.1",
                    String.valueOf(containerPort)).ok();
        }
        return respond(url(hostPort) + "/");
    }

    /** 같은 실행의 이전 수집본 이미지를 지운다. */
    private void removeOldImages(long runId, String keep) {
        var listed = docker.run(30, "images", "metricfolio-run" + runId, "--format", "{{.Repository}}:{{.Tag}}");
        if (!listed.ok()) {
            return;
        }
        for (String image : listed.output().split("\\s+")) {
            if (!image.isBlank() && !image.equals(keep)) {
                docker.run(60, "image", "rm", image);
            }
        }
    }

    public boolean busy(long runId) {
        State state = states.get(runId);
        return state != null && (state.status() == Status.BUILDING || state.status() == Status.STARTING);
    }

    /**
     * 삭제·초기화 전에 이 실행 전용 결과물 컨테이너와 이미지를 모두 지운다. 이름·레이블이 실행 ID로 정해진 자원만 대상이다.
     * 지우지 못하면 예외를 던져 호출자가 성공으로 표시하지 않게 한다.
     */
    public void remove(long runId) {
        if (busy(runId)) {
            throw new IllegalStateException("결과물 컨테이너를 준비 중입니다. 준비가 끝난 뒤 다시 시도하세요.");
        }
        if (!docker.available()) {
            boolean everStarted = states.containsKey(runId) || store.events(runId).stream().anyMatch(e -> e.type().startsWith("PREVIEW_"));
            if (everStarted) {
                throw new IllegalStateException("Docker를 사용할 수 없어 결과물 컨테이너를 정리하지 못했습니다. Docker를 시작한 뒤 다시 시도하세요.");
            }
            return;
        }
        var removed = docker.run(60, "rm", "-f", containerName(runId));
        if (!removed.ok()) {
            throw new IllegalStateException("결과물 컨테이너를 정리하지 못했습니다: " + removed.tail(300));
        }
        var listed = docker.run(30, "images", "metricfolio-run" + runId, "--format", "{{.Repository}}:{{.Tag}}");
        if (!listed.ok()) {
            throw new IllegalStateException("결과물 이미지를 조회하지 못했습니다: " + listed.tail(300));
        }
        for (String image : listed.output().strip().split("\\s+")) {
            if (image.startsWith("metricfolio-run" + runId + ":")) {
                var gone = docker.run(60, "image", "rm", "-f", image);
                if (!gone.ok()) {
                    throw new IllegalStateException("결과물 이미지를 정리하지 못했습니다: " + gone.tail(300));
                }
            }
        }
        states.remove(runId);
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

    static final String PROBE_IMAGE = "busybox:1.37";

    private String url(int port) {
        return "http://" + properties.publicHost() + ":" + port;
    }

    static String containerName(long runId) {
        return "metricfolio-preview-run" + runId;
    }
}
