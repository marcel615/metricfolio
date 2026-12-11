package io.metricfolio.lab.web;

import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.benchmark.BenchmarkCatalog;
import io.metricfolio.lab.experiment.ExperimentService;
import io.metricfolio.lab.experiment.ExperimentService.GroupEdit;
import io.metricfolio.lab.experiment.RunLifecycleService;
import io.metricfolio.lab.review.ReviewContract;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Experiment;
import io.metricfolio.lab.store.Records.Group;
import io.metricfolio.lab.store.Records.Run;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class PageController {

    private static final Pattern SELECTION_KEY = Pattern.compile("(\\d+)-(\\d+)-(\\d+)");

    /** 결과 비교에서 한쪽에 선택한 실험·비교군·회차. 과제가 바뀌어도 유지된다. */
    private record Selection(long experimentId, long groupId, int attempt) {

        String key() {
            return experimentId + "-" + groupId + "-" + attempt;
        }
    }

    private final LabStore store;
    private final BenchmarkCatalog catalog;
    private final ExperimentService experiments;
    private final RunLifecycleService lifecycle;
    private final RunViews runViews;

    public PageController(LabStore store, BenchmarkCatalog catalog, ExperimentService experiments, RunLifecycleService lifecycle,
            RunViews runViews) {
        this.store = store;
        this.catalog = catalog;
        this.experiments = experiments;
        this.lifecycle = lifecycle;
        this.runViews = runViews;
    }

    @GetMapping("/")
    public String dashboard(Model model) {
        List<Experiment> all = store.experiments();
        model.addAttribute("experiments", all.subList(0, Math.min(8, all.size())));
        model.addAttribute("benchmarks", catalog.active());
        return "dashboard";
    }

    @GetMapping("/benchmarks")
    public String benchmarks(Model model) {
        model.addAttribute("benchmarks", catalog.active());
        model.addAttribute("legacy", catalog.all().stream().filter(b -> catalog.isLegacy(b.id())).toList());
        return "benchmarks";
    }

    @GetMapping("/benchmarks/{id}")
    public String benchmark(@PathVariable String id, Model model) {
        model.addAttribute("benchmark", catalog.get(id));
        model.addAttribute("successor", catalog.successorOf(id).orElse(null));
        model.addAttribute("runs", store.runsForBenchmark(id).stream().map(runViews::view).toList());
        return "benchmark";
    }

    @GetMapping("/experiments")
    public String experimentList(Model model) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Experiment e : store.experiments()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("experiment", e);
            row.put("groups", store.groups(e.id()));
            rows.add(row);
        }
        model.addAttribute("rows", rows);
        return "experiments";
    }

    @GetMapping("/experiments/new")
    public String newExperiment() {
        return "experiment-new";
    }

    @PostMapping("/experiments")
    public String createExperiment(@RequestParam String name, @RequestParam(required = false) String description,
            @RequestParam String agent, @RequestParam String model, @RequestParam(required = false) String effort,
            RedirectAttributes redirect, Model page) {
        try {
            long id = experiments.create(name, description, agent, model, effort);
            redirect.addFlashAttribute("message", "실험을 만들었습니다. 수행할 과제의 새 실행을 준비하세요.");
            return "redirect:/experiments/" + id;
        } catch (IllegalArgumentException e) {
            page.addAttribute("error", e.getMessage());
            return "experiment-new";
        }
    }

    @GetMapping("/experiments/{id}")
    public String experiment(@PathVariable long id, Model model) {
        Experiment experiment = store.experiment(id).orElseThrow(() -> new NoSuchElementException("실험 없음: " + id));
        List<Group> groups = store.groups(id);
        Map<String, List<RunView>> cells = new LinkedHashMap<>();
        for (Run r : store.runs(id)) {
            cells.computeIfAbsent(r.groupId() + "|" + r.benchmarkId(), k -> new ArrayList<>()).add(runViews.view(r));
        }
        model.addAttribute("experiment", experiment);
        model.addAttribute("groups", groups);
        model.addAttribute("multiGroup", groups.size() > 1);
        model.addAttribute("benchmarks", store.experimentBenchmarks(id).stream().map(catalog::get).toList());
        model.addAttribute("cells", cells);
        return "experiment";
    }

    @GetMapping("/experiments/{id}/edit")
    public String editExperiment(@PathVariable long id, Model model) {
        model.addAttribute("experiment", store.experiment(id).orElseThrow(() -> new NoSuchElementException("실험 없음: " + id)));
        model.addAttribute("groups", store.groups(id));
        model.addAttribute("multiGroup", store.groups(id).size() > 1);
        model.addAttribute("hasRuns", !store.runs(id).isEmpty());
        return "experiment-edit";
    }

    @PostMapping("/experiments/{id}/edit")
    public String updateExperiment(@PathVariable long id, @RequestParam String name, @RequestParam(required = false) String description,
            @RequestParam(name = "groupId") List<Long> groupIds, @RequestParam(name = "agent") List<String> agents,
            @RequestParam(name = "model") List<String> models, @RequestParam(name = "effort", required = false) List<String> efforts,
            RedirectAttributes redirect, Model page) {
        List<GroupEdit> edits = new ArrayList<>();
        for (int i = 0; i < groupIds.size(); i++) {
            edits.add(new GroupEdit(groupIds.get(i), agents.get(i), models.get(i), efforts != null && i < efforts.size() ? efforts.get(i) : null));
        }
        try {
            experiments.update(id, name, description, edits);
        } catch (IllegalArgumentException e) {
            page.addAttribute("error", e.getMessage());
            return editExperiment(id, page);
        }
        redirect.addFlashAttribute("message", "실험 정보를 수정했습니다. 기존 실행의 수집 로그·측정값·결과물·평가는 바뀌지 않습니다.");
        return "redirect:/experiments/" + id;
    }

    @GetMapping("/experiments/{id}/delete")
    public String confirmDeleteExperiment(@PathVariable long id, Model model) {
        Experiment experiment = store.experiment(id).orElseThrow(() -> new NoSuchElementException("실험 없음: " + id));
        var impact = lifecycle.impact(store.runs(id));
        model.addAttribute("title", "실험 삭제");
        model.addAttribute("target", "실험 '" + experiment.name() + "'");
        model.addAttribute("scope", List.of(
                "이 실험의 모든 실행 " + impact.runs() + "개와 비교 조건·과제 연결·실험 기록",
                "실행별 DB 기록(이벤트, 수집 " + impact.collections() + "건, 검증, 독립 AI 리뷰, 사용자 평가 " + impact.evaluations() + "건)",
                "Metricfolio가 만든 결과물 작업 공간, 수집 스냅샷·복사된 로그·결과물",
                "이 실행들의 결과물 컨테이너와 이미지" + (impact.previewActive() ? "(현재 실행 중인 컨테이너는 중지됩니다)" : "")));
        model.addAttribute("keep", "다른 실험·실행, 공통 벤치마크 자료, Codex·Claude Code 원본 세션 로그, 에이전트를 실행한 외부 디렉터리는 삭제하지 않습니다.");
        model.addAttribute("action", "/experiments/" + id + "/delete");
        model.addAttribute("cancel", "/experiments/" + id);
        model.addAttribute("button", "실험 삭제");
        return "confirm";
    }

    @PostMapping("/experiments/{id}/delete")
    public String deleteExperiment(@PathVariable long id, @RequestParam(required = false) String confirm, RedirectAttributes redirect) {
        if (!"true".equals(confirm)) {
            throw new IllegalArgumentException("삭제 확인이 필요합니다");
        }
        try {
            lifecycle.deleteExperiment(id);
        } catch (IllegalStateException e) {
            redirect.addFlashAttribute("error", e.getMessage());
            return "redirect:/experiments/" + id;
        }
        redirect.addFlashAttribute("message", "실험과 모든 실행의 자료를 삭제했습니다.");
        return "redirect:/experiments";
    }

    @PostMapping("/experiments/{id}/runs")
    public String prepareRun(@PathVariable long id, @RequestParam long groupId, @RequestParam String benchmarkId, RedirectAttributes redirect) {
        long runId = experiments.prepareRun(id, groupId, benchmarkId);
        redirect.addFlashAttribute("message", "독립 작업 공간을 준비했습니다. 아래 안내에 따라 에이전트에서 과제를 수행하세요.");
        return "redirect:/runs/" + runId;
    }

    @GetMapping("/compare")
    public String compare(@RequestParam(required = false) String benchmark, @RequestParam(required = false) String left,
            @RequestParam(required = false) String right, Model model) {
        List<Benchmark> all = catalog.all();
        Benchmark selected = benchmark == null ? all.get(0) : catalog.get(benchmark);
        List<RunView> candidates = store.runsForBenchmark(selected.id()).stream().map(runViews::view).toList();
        model.addAttribute("benchmarks", all);
        model.addAttribute("legacyIds", all.stream().filter(b -> catalog.isLegacy(b.id())).map(Benchmark::id).toList());
        model.addAttribute("benchmark", selected);
        model.addAttribute("criteria", ReviewContract.CRITERIA);
        model.addAttribute("candidates", candidates);
        Selection leftSel = parse(left);
        Selection rightSel = parse(right);
        RunView l = resolve(leftSel, selected);
        RunView r = resolve(rightSel, selected);
        model.addAttribute("left", l);
        model.addAttribute("right", r);
        model.addAttribute("leftKey", leftSel == null ? "" : leftSel.key());
        model.addAttribute("rightKey", rightSel == null ? "" : rightSel.key());
        // 선택한 실험·회차에 이 과제의 실행이 없으면 다른 실행으로 대체하지 않고 '실행 없음'으로 표시한다.
        model.addAttribute("leftMissing", leftSel != null && l == null ? describe(leftSel) : null);
        model.addAttribute("rightMissing", rightSel != null && r == null ? describe(rightSel) : null);
        model.addAttribute("sides", l != null && r != null ? List.of(l, r) : List.of());
        model.addAttribute("back", "/compare?benchmark=" + selected.id() + "&left=" + (leftSel == null ? "" : leftSel.key())
                + "&right=" + (rightSel == null ? "" : rightSel.key()));
        return "compare";
    }

    /** `실험-비교군-회차` 선택 기준 또는 이전 링크의 실행 ID를 해석한다. */
    private Selection parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Matcher m = SELECTION_KEY.matcher(value.trim());
        if (m.matches()) {
            return new Selection(Long.parseLong(m.group(1)), Long.parseLong(m.group(2)), Integer.parseInt(m.group(3)));
        }
        if (value.trim().matches("\\d{1,18}")) {
            return store.run(Long.parseLong(value.trim())).map(run -> new Selection(run.experimentId(), run.groupId(), run.attempt()))
                    .orElse(null);
        }
        return null;
    }

    private RunView resolve(Selection selection, Benchmark benchmark) {
        if (selection == null) {
            return null;
        }
        Optional<Run> run = store.runByKey(selection.experimentId(), selection.groupId(), selection.attempt(), benchmark.id());
        return run.map(runViews::view).orElse(null);
    }

    private String describe(Selection selection) {
        String name = store.experiment(selection.experimentId()).map(Experiment::name).orElse("삭제된 실험");
        boolean multi = store.groupCount(selection.experimentId()) > 1;
        String group = multi ? store.groups(selection.experimentId()).stream().filter(g -> g.id() == selection.groupId())
                .map(g -> " · " + g.label()).findFirst().orElse("") : "";
        return name + group + " · #" + selection.attempt();
    }
}
