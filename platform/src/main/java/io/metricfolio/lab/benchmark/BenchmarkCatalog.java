package io.metricfolio.lab.benchmark;

import io.metricfolio.lab.LabProperties;
import io.metricfolio.lab.support.Files2;
import io.metricfolio.lab.support.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** 저장소의 benchmarks 디렉터리에서 과제 정의를 읽는다. 과제 원본은 버전 관리되는 파일이다. */
@Component
public class BenchmarkCatalog {

    private static final List<String> ORDER = List.of("interior-planner", "tower-defense-v2", "space-explorer-v2",
            "traffic-sim", "tower-defense", "space-explorer");

    private final Path root;
    private final Map<String, Benchmark> benchmarks = new LinkedHashMap<>();
    /** 이전 과제 ID → 이를 대체한 신규 과제 ID. */
    private final Map<String, String> successors = new LinkedHashMap<>();

    public BenchmarkCatalog(LabProperties properties) {
        this.root = properties.benchmarksDir().toAbsolutePath().normalize();
        load();
    }

    private void load() {
        if (!Files.isDirectory(root)) {
            throw new IllegalStateException("벤치마크 디렉터리가 없습니다: " + root);
        }
        List<Benchmark> loaded = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : dirs.filter(d -> Files.isRegularFile(d.resolve("benchmark.json"))).toList()) {
                loaded.add(read(dir));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        loaded.sort(Comparator.comparingInt(b -> ORDER.indexOf(b.id()) < 0 ? 99 : ORDER.indexOf(b.id())));
        loaded.forEach(b -> benchmarks.put(b.id(), b));
        for (Benchmark b : loaded) {
            for (String old : b.supersedes()) {
                if (!benchmarks.containsKey(old)) {
                    throw new IllegalStateException("대체 대상 과제가 없습니다: " + b.id() + " → " + old);
                }
                if (successors.putIfAbsent(old, b.id()) != null) {
                    throw new IllegalStateException("과제를 대체하는 과제가 둘 이상입니다: " + old);
                }
            }
        }
        rejectCycles(successors);
    }

    /** 대체 관계(이전 id → 후속 id)에 자기 참조나 순환이 있으면 거절한다. 순환에 속한 과제는 모두 신규 실험 목록에서 사라지기 때문이다. */
    public static void rejectCycles(Map<String, String> successors) {
        for (String start : successors.keySet()) {
            String cursor = successors.get(start);
            for (int hops = 0; cursor != null && hops <= successors.size(); hops++) {
                if (cursor.equals(start)) {
                    throw new IllegalStateException("과제 대체 관계가 순환합니다: " + start);
                }
                cursor = successors.get(cursor);
            }
        }
    }

    private Benchmark read(Path dir) {
        JsonNode j = Json.tree(Files2.readString(dir.resolve("benchmark.json")));
        List<Benchmark.Requirement> reqs = new ArrayList<>();
        for (JsonNode r : j.path("requirements")) {
            reqs.add(new Benchmark.Requirement(r.path("id").asString(), r.path("text").asString(), strings(r.path("checks"))));
        }
        return new Benchmark(
                j.path("id").asString(),
                j.path("version").asString(),
                j.path("title").asString(),
                j.path("category").asString(),
                j.path("summary").asString(),
                j.path("toolchain").asString(),
                strings(j.path("stack")),
                List.copyOf(reqs),
                strings(j.path("unverifiedNotes")),
                strings(j.path("evaluationFocus")),
                strings(j.path("userEvaluationHints")),
                strings(j.path("supersedes")),
                j.path("runtime").path("port").asInt(8080),
                Files2.readString(dir.resolve("PROMPT.md")),
                Files2.treeHash(dir),
                dir);
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return List.copyOf(out);
    }

    /** 조회·비교할 수 있는 모든 과제(이전 버전 포함). */
    public List<Benchmark> all() {
        return List.copyOf(benchmarks.values());
    }

    /** 신규 실험의 기본 대상. 신규 과제가 대체한 이전 과제는 제외한다. */
    public List<Benchmark> active() {
        return benchmarks.values().stream().filter(b -> !successors.containsKey(b.id())).toList();
    }

    public boolean isLegacy(String id) {
        return successors.containsKey(id);
    }

    /** 이 과제를 대체한 신규 과제. 없으면 비어 있다. */
    public Optional<Benchmark> successorOf(String id) {
        return Optional.ofNullable(successors.get(id)).map(benchmarks::get);
    }

    public Optional<Benchmark> find(String id) {
        return Optional.ofNullable(benchmarks.get(id));
    }

    public Benchmark get(String id) {
        return find(id).orElseThrow(() -> new NoSuchElementException("벤치마크 없음: " + id));
    }

    public Path toolchainsDir() {
        return root.resolve("_toolchains");
    }
}
