package io.metricfolio.lab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.benchmark.BenchmarkCatalog;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** 신규 과제 세트(최신 버전)와 이전 버전의 공존, 그리고 정적 리소스 캐시 무효화를 정상 진입점(HTTP)으로 검증한다. */
@SpringBootTest
@AutoConfigureMockMvc
class BenchmarkVersionsTest {

    static final Path HOME;

    static {
        try {
            HOME = Files.createTempDirectory("mf-versions-home");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:mem:versions;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH");
        r.add("spring.datasource.username", () -> "sa");
        r.add("spring.datasource.password", () -> "");
        r.add("metricfolio.home", HOME::toString);
        r.add("metricfolio.benchmarks-dir", () -> "../benchmarks");
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    BenchmarkCatalog catalog;

    @Test
    @DisplayName("신규 과제 세트는 이전 버전을 대체하고 이전 버전은 정의 그대로 조회된다")
    void newSetSupersedesLegacy() {
        assertThat(catalog.active()).extracting(Benchmark::id).containsExactly("interior-planner", "tower-defense-v2", "space-explorer-v2");
        assertThat(catalog.all()).extracting(Benchmark::id).contains("traffic-sim", "tower-defense", "space-explorer");
        assertThat(catalog.isLegacy("traffic-sim")).isTrue();
        assertThat(catalog.isLegacy("interior-planner")).isFalse();
        assertThat(catalog.successorOf("traffic-sim")).get().extracting(Benchmark::id).isEqualTo("interior-planner");
        assertThat(catalog.successorOf("tower-defense")).get().extracting(Benchmark::id).isEqualTo("tower-defense-v2");
        assertThat(catalog.successorOf("space-explorer")).get().extracting(Benchmark::id).isEqualTo("space-explorer-v2");
        // 이전 버전은 버전·요구사항이 그대로이며 신규 과제와 다른 정의(해시)다.
        assertThat(catalog.get("tower-defense").version()).isEqualTo("1.0.0");
        assertThat(catalog.get("tower-defense-v2").version()).isEqualTo("2.0.0");
        assertThat(catalog.get("tower-defense").hash()).isNotEqualTo(catalog.get("tower-defense-v2").hash());
    }

    @Test
    @DisplayName("과제 대체 관계의 자기 참조와 순환은 거절한다")
    void rejectsSupersedesCycles() {
        BenchmarkCatalog.rejectCycles(java.util.Map.of("a", "b", "b", "c"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> BenchmarkCatalog.rejectCycles(java.util.Map.of("a", "a")))
                .isInstanceOf(IllegalStateException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> BenchmarkCatalog.rejectCycles(java.util.Map.of("a", "b", "b", "a")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("신규 과제는 확정 TASK.md 전문과 에셋·최소 실행 계약을 갖고 내부 구현을 강제하지 않는다")
    void newBenchmarksCarryTaskAndAssets() throws Exception {
        for (Benchmark b : catalog.active()) {
            assertThat(b.prompt()).contains("## 7. 범위 제외").contains("## 8. 빌드 및 실행 계약").contains("assets/");
            assertThat(b.prompt()).doesNotContain("/api/").doesNotContain("createGame");
            assertThat(b.prompt()).doesNotContain("20분").doesNotContain("제한 시간").doesNotContain("시간 안에");
            Path assets = b.starterDir().resolve("assets");
            assertThat(assets.resolve("README.md")).as(b.id() + " assets/README.md").exists();
            assertThat(assets.resolve("catalog.json")).as(b.id() + " assets/catalog.json").exists();
            assertThat(b.requirements()).isNotEmpty();
            assertThat(b.validationDir().resolve("validate.mjs")).exists();
            assertThat(catalog.toolchainsDir().resolve(b.toolchain()).resolve("Dockerfile")).exists();
        }
    }

    @Test
    @DisplayName("벤치마크 화면은 최신 과제와 이전 버전을 구분하고 이전 버전에는 후속 과제를 안내한다")
    void pagesSeparateLegacy() throws Exception {
        mvc.perform(get("/benchmarks")).andExpect(status().isOk())
                .andExpect(content().string(containsString("3D 인테리어 설계 시뮬레이터")))
                .andExpect(content().string(containsString("이전 버전")))
                .andExpect(content().string(containsString("도시 교통 시뮬레이터")));
        mvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(content().string(containsString("3D 인테리어 설계 시뮬레이터")))
                .andExpect(content().string(not(containsString("도시 교통 시뮬레이터"))));
        mvc.perform(get("/benchmarks/traffic-sim")).andExpect(status().isOk())
                .andExpect(content().string(containsString("이전 버전 과제입니다")))
                .andExpect(content().string(containsString("3D 인테리어 설계 시뮬레이터")));
        mvc.perform(get("/benchmarks/interior-planner")).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("이전 버전 과제입니다"))));
        mvc.perform(get("/compare").param("benchmark", "interior-planner")).andExpect(status().isOk())
                .andExpect(content().string(containsString("도시 교통 시뮬레이터 (이전 버전)")));
    }

    @Test
    @DisplayName("정적 리소스 URL에 내용 해시가 붙어 일반 새로고침만으로 변경된 JS·CSS를 받는다")
    void staticResourcesAreContentVersioned() throws Exception {
        String html = mvc.perform(get("/")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        for (String ext : new String[] {"css", "js"}) {
            Matcher m = Pattern.compile("/app-([0-9a-f]{32})\\." + ext).matcher(html);
            assertThat(m.find()).as("버전이 붙은 app." + ext + " 참조").isTrue();
            String versioned = m.group();
            mvc.perform(get(versioned)).andExpect(status().isOk());
            // 이전 URL을 가진 기존 캐시·북마크도 계속 응답한다.
            mvc.perform(get("/app." + ext)).andExpect(status().isOk());
        }
        // 모든 화면이 같은 버전 URL을 쓴다.
        String other = mvc.perform(get("/benchmarks")).andReturn().getResponse().getContentAsString();
        assertThat(other).contains(Pattern.compile("/app-[0-9a-f]{32}\\.js").matcher(html).results().findFirst().orElseThrow().group());
    }
}
