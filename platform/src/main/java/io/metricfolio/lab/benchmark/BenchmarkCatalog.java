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

    private static final List<String> ORDER = List.of("traffic-sim", "tower-defense", "space-explorer");

    private final Path root;
    private final Map<String, Benchmark> benchmarks = new LinkedHashMap<>();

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

    public List<Benchmark> all() {
        return List.copyOf(benchmarks.values());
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
