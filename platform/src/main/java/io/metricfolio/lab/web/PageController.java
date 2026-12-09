package io.metricfolio.lab.web;

import io.metricfolio.lab.benchmark.Benchmark;
import io.metricfolio.lab.benchmark.BenchmarkCatalog;
import io.metricfolio.lab.experiment.ExperimentService;
import io.metricfolio.lab.experiment.ExperimentService.GroupInput;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.Experiment;
import io.metricfolio.lab.store.Records.Group;
import io.metricfolio.lab.store.Records.Run;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class PageController {

    private final LabStore store;
    private final BenchmarkCatalog catalog;
    private final ExperimentService experiments;
    private final RunViews runViews;

    public PageController(LabStore store, BenchmarkCatalog catalog, ExperimentService experiments, RunViews runViews) {
        this.store = store;
        this.catalog = catalog;
        this.experiments = experiments;
        this.runViews = runViews;
    }

    @GetMapping("/")
    public String dashboard(Model model) {
        List<Experiment> all = store.experiments();
        model.addAttribute("experiments", all.subList(0, Math.min(8, all.size())));
        model.addAttribute("recentRuns", store.recentRuns(12).stream().map(runViews::view).toList());
        Map<String, Long> comparable = new LinkedHashMap<>();
        for (Benchmark b : catalog.all()) {
            comparable.put(b.id(), store.runsForBenchmark(b.id()).stream().filter(r -> r.status().startsWith("COLLECT")).count());
        }
        model.addAttribute("benchmarks", catalog.all());
        model.addAttribute("comparable", comparable);
        return "dashboard";
    }

    @GetMapping("/benchmarks")
    public String benchmarks(Model model) {
        model.addAttribute("benchmarks", catalog.all());
        return "benchmarks";
    }

    @GetMapping("/benchmarks/{id}")
    public String benchmark(@PathVariable String id, Model model) {
        model.addAttribute("benchmark", catalog.get(id));
        model.addAttribute("runs", store.runsForBenchmark(id).stream().map(runViews::view).toList());
        return "benchmark";
    }

    @GetMapping("/experiments")
    public String experimentList(Model model) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Experiment e : store.experiments()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("experiment", e);
            row.put("benchmarks", store.experimentBenchmarks(e.id()));
            row.put("groups", store.groups(e.id()));
            row.put("runs", store.runs(e.id()).size());
            rows.add(row);
        }
        model.addAttribute("rows", rows);
        return "experiments";
    }

    @GetMapping("/experiments/new")
    public String newExperiment(Model model) {
        model.addAttribute("benchmarks", catalog.all());
        return "experiment-new";
    }

    @PostMapping("/experiments")
    public String createExperiment(@RequestParam String name, @RequestParam(required = false) String description,
            @RequestParam(name = "benchmarks", required = false) List<String> benchmarkIds,
            @RequestParam(name = "groupLabel", required = false) List<String> labels,
            @RequestParam(name = "groupAgent", required = false) List<String> agents,
            @RequestParam(name = "groupModel", required = false) List<String> models,
            @RequestParam(name = "groupEffort", required = false) List<String> efforts,
            @RequestParam(name = "groupWorkflow", required = false) List<String> workflows,
            @RequestParam(name = "groupWorkflowVersion", required = false) List<String> versions,
            @RequestParam(name = "groupInstructions", required = false) List<String> instructions,
            RedirectAttributes redirect, Model model) {
        List<GroupInput> groups = new ArrayList<>();
        int n = labels == null ? 0 : labels.size();
        for (int i = 0; i < n; i++) {
            groups.add(new GroupInput(labels.get(i), at(agents, i), at(models, i), at(efforts, i), at(workflows, i), at(versions, i),
                    at(instructions, i)));
        }
        try {
            long id = experiments.create(name, description, benchmarkIds, groups);
            redirect.addFlashAttribute("message", "실험을 만들었습니다. 비교군·과제별로 실행을 준비하세요.");
            return "redirect:/experiments/" + id;
        } catch (IllegalArgumentException e) {
            model.addAttribute("error", e.getMessage());
            model.addAttribute("benchmarks", catalog.all());
            return "experiment-new";
        }
    }

    private static String at(List<String> list, int i) {
        return list != null && i < list.size() ? list.get(i) : null;
    }

    @GetMapping("/experiments/{id}")
    public String experiment(@PathVariable long id, Model model) {
        Experiment experiment = store.experiment(id).orElseThrow();
        List<Group> groups = store.groups(id);
        List<String> benchmarkIds = store.experimentBenchmarks(id);
        List<Run> runs = store.runs(id);
        Map<String, List<RunView>> cells = new LinkedHashMap<>();
        for (Run r : runs) {
            cells.computeIfAbsent(r.groupId() + "|" + r.benchmarkId(), k -> new ArrayList<>()).add(runViews.view(r));
        }
        model.addAttribute("experiment", experiment);
        model.addAttribute("groups", groups);
        model.addAttribute("benchmarks", benchmarkIds.stream().map(catalog::get).toList());
        model.addAttribute("cells", cells);
        return "experiment";
    }

    @PostMapping("/experiments/{id}/runs")
    public String prepareRun(@PathVariable long id, @RequestParam long groupId, @RequestParam String benchmarkId, RedirectAttributes redirect) {
        long runId = experiments.prepareRun(id, groupId, benchmarkId);
        redirect.addFlashAttribute("message", "독립 작업 공간을 준비했습니다. 아래 안내에 따라 외부 에이전트에서 과제를 수행하세요.");
        return "redirect:/runs/" + runId;
    }

    @GetMapping("/compare")
    public String compare(@RequestParam(required = false) String benchmark, @RequestParam(required = false) Long left,
            @RequestParam(required = false) Long right, Model model) {
        List<Benchmark> all = catalog.all();
        Benchmark selected = benchmark == null ? all.get(0) : catalog.get(benchmark);
        List<RunView> candidates = store.runsForBenchmark(selected.id()).stream().map(runViews::view).toList();
        model.addAttribute("benchmarks", all);
        model.addAttribute("benchmark", selected);
        model.addAttribute("criteria", io.metricfolio.lab.review.ReviewContract.CRITERIA);
        model.addAttribute("candidates", candidates);
        RunView l = left == null ? null : runViews.view(left);
        RunView r = right == null ? null : runViews.view(right);
        if ((l != null && !l.run().benchmarkId().equals(selected.id())) || (r != null && !r.run().benchmarkId().equals(selected.id()))) {
            model.addAttribute("error", "같은 과제의 실행만 비교할 수 있습니다.");
            l = null;
            r = null;
        }
        model.addAttribute("left", l);
        model.addAttribute("right", r);
        model.addAttribute("sides", l != null && r != null ? List.of(l, r) : List.of());
        return "compare";
    }
}
