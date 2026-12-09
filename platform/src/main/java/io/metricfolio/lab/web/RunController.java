package io.metricfolio.lab.web;

import io.metricfolio.lab.collect.CollectionService;
import io.metricfolio.lab.experiment.ExperimentService;
import io.metricfolio.lab.preview.PreviewService;
import io.metricfolio.lab.review.ReviewContract;
import io.metricfolio.lab.review.ReviewService;
import io.metricfolio.lab.store.LabStore;
import io.metricfolio.lab.store.Records.AgentSession;
import io.metricfolio.lab.store.Records.Run;
import io.metricfolio.lab.support.Files2;
import io.metricfolio.lab.validation.ValidationService;
import io.metricfolio.lab.workspace.WorkspaceService;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class RunController {

    private final LabStore store;
    private final RunViews runViews;
    private final ExperimentService experiments;
    private final CollectionService collections;
    private final ValidationService validations;
    private final PreviewService previews;
    private final ReviewService reviews;

    public RunController(LabStore store, RunViews runViews, ExperimentService experiments, CollectionService collections,
            ValidationService validations, PreviewService previews, ReviewService reviews) {
        this.store = store;
        this.runViews = runViews;
        this.experiments = experiments;
        this.collections = collections;
        this.validations = validations;
        this.previews = previews;
        this.reviews = reviews;
    }

    @GetMapping("/runs/{id}")
    public String run(@PathVariable long id, @RequestParam(defaultValue = "false") boolean detect, Model model) {
        RunView view = runViews.view(id);
        AgentSession agentSession = store.agentSession(id).orElse(null);
        model.addAttribute("v", view);
        model.addAttribute("agentSession", agentSession);
        var run = view.run();
        boolean automatic = run.sessionMarker() != null && (agentSession == null || agentSession.sessionId() == null);
        model.addAttribute("automaticSession", automatic);
        if (automatic) {
            model.addAttribute("automaticPrompt", "[Metricfolio run " + run.sessionMarker() + "]\n"
                    + "결과물 작업 공간 " + view.workspaceHostPath()
                    + "의 TASK.md에 정의된 과제를 수행하고, 해당 작업 공간에 결과물을 저장하세요.");
        }
        model.addAttribute("hasClaudeDelegationSettings",
                Files.isRegularFile(Path.of(view.run().workspaceDir()).resolve(WorkspaceService.CLAUDE_SETTINGS)));
        model.addAttribute("events", store.events(id));
        model.addAttribute("criteria", ReviewContract.CRITERIA);
        if (detect) {
            var found = collections.discover(view.run(), view.group(), agentSession);
            model.addAttribute("detected", found);
        }
        model.addAttribute("autoRefresh", view.validationRunning() || view.previewBusy());
        return "run";
    }

    @PostMapping("/runs/{id}/agent-session")
    public String configureAgentSession(@PathVariable long id, @RequestParam String cwd,
            @RequestParam(defaultValue = "") String sessionId, RedirectAttributes redirect) {
        collections.configureAgentSession(id, cwd, sessionId);
        redirect.addFlashAttribute("message", "에이전트 실행 설정을 저장했습니다.");
        return "redirect:/runs/" + id;
    }

    @PostMapping("/runs/{id}/delegation-settings")
    public String prepareDelegationSettings(@PathVariable long id, RedirectAttributes redirect) {
        experiments.prepareDelegationSettings(id);
        redirect.addFlashAttribute("message", "독립 위임에 사용할 Claude Code 설정을 준비했습니다.");
        return "redirect:/runs/" + id;
    }

    @PostMapping("/runs/{id}/submit")
    public String submit(@PathVariable long id, RedirectAttributes redirect) {
        experiments.submitAndCollect(id);
        redirect.addFlashAttribute("message", "수행 완료를 기록하고 결과를 수집했습니다.");
        return "redirect:/runs/" + id;
    }

    @PostMapping("/runs/{id}/collect")
    public String collect(@PathVariable long id, RedirectAttributes redirect) {
        experiments.recollect(id);
        redirect.addFlashAttribute("message", "결과를 다시 수집했습니다. 이전 수집 자료는 보존됩니다.");
        return "redirect:/runs/" + id;
    }

    @PostMapping("/runs/{id}/validate")
    public String validate(@PathVariable long id, RedirectAttributes redirect) {
        Run run = store.run(id).orElseThrow();
        long validationId = validations.create(run);
        validations.execute(validationId);
        redirect.addFlashAttribute("message", "공통 검증을 시작했습니다. 처음 실행은 도구 이미지와 의존성 다운로드로 수 분이 걸릴 수 있습니다.");
        return "redirect:/runs/" + id + "#validation";
    }

    @PostMapping("/runs/{id}/preview/start")
    public String startPreview(@PathVariable long id, @RequestParam(required = false) String back, RedirectAttributes redirect) {
        if (store.latestCollection(id).isEmpty()) {
            throw new IllegalStateException("먼저 결과를 수집하세요");
        }
        previews.markBuilding(id);
        previews.start(id);
        redirect.addFlashAttribute("message", "결과물 컨테이너를 준비합니다.");
        return "redirect:" + safeBack(back, "/runs/" + id);
    }

    @PostMapping("/runs/{id}/preview/stop")
    public String stopPreview(@PathVariable long id, @RequestParam(required = false) String back) {
        previews.stop(id);
        return "redirect:" + safeBack(back, "/runs/" + id);
    }

    private static String safeBack(String back, String fallback) {
        return back != null && back.startsWith("/") && !back.startsWith("//") ? back : fallback;
    }

    @GetMapping("/runs/{id}/review-package")
    public void reviewPackage(@PathVariable long id, HttpServletResponse response) throws IOException {
        RunView v = runViews.view(id);
        if (v.collection() == null) {
            throw new IllegalStateException("먼저 결과를 수집하세요");
        }
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"review-" + v.run().blindId() + ".zip\"");
        reviews.writePackage(v.run(), v.benchmark(), v.collection(), v.validation(), response.getOutputStream());
        store.addEvent(id, "REVIEW_PACKAGE_EXPORTED", v.run().blindId());
    }

    @PostMapping("/runs/{id}/reviews")
    public String importReview(@PathVariable long id, @RequestParam(required = false) MultipartFile file,
            @RequestParam(required = false) String json, RedirectAttributes redirect) throws IOException {
        String raw = file != null && !file.isEmpty() ? new String(file.getBytes(), StandardCharsets.UTF_8) : json;
        if (raw == null || raw.isBlank()) {
            redirect.addFlashAttribute("error", "리뷰 결과 JSON 파일을 선택하거나 내용을 붙여 넣으세요.");
            return "redirect:/runs/" + id + "#review";
        }
        List<String> errors = reviews.importReview(store.run(id).orElseThrow(), raw);
        if (errors.isEmpty()) {
            redirect.addFlashAttribute("message", "독립 리뷰 결과를 가져왔습니다.");
        } else {
            redirect.addFlashAttribute("error", "유효하지 않은 리뷰 결과라 평가로 사용하지 않습니다: " + String.join(", ", errors));
        }
        return "redirect:/runs/" + id + "#review";
    }

    @PostMapping("/runs/{id}/evaluations")
    public String evaluate(@PathVariable long id, @RequestParam int visual, @RequestParam int usability, @RequestParam int interaction,
            @RequestParam int stability, @RequestParam int satisfaction, @RequestParam(required = false) String comment,
            @RequestParam(required = false) String back, RedirectAttributes redirect) {
        for (int score : new int[] {visual, usability, interaction, stability, satisfaction}) {
            if (score < 1 || score > 5) {
                throw new IllegalArgumentException("점수는 1~5입니다");
            }
        }
        store.run(id).orElseThrow();
        store.createUserEvaluation(id, visual, usability, interaction, stability, satisfaction, comment == null || comment.isBlank() ? null : comment.trim());
        store.addEvent(id, "USER_EVALUATED", null);
        redirect.addFlashAttribute("message", "사용자 평가를 저장했습니다.");
        return "redirect:" + safeBack(back, "/runs/" + id + "#user-evaluation");
    }

    @GetMapping("/runs/{id}/source")
    public String source(@PathVariable long id, @RequestParam(required = false) String path, Model model) {
        RunView v = runViews.view(id);
        if (v.collection() == null) {
            throw new IllegalStateException("수집된 소스가 없습니다");
        }
        Path root = Path.of(v.collection().snapshotDir());
        model.addAttribute("v", v);
        model.addAttribute("files", Files2.listFiles(root).stream().map(p -> p.toString().replace('\\', '/')).toList());
        if (path != null) {
            Path file = Files2.safeResolve(root, path);
            model.addAttribute("path", path);
            try {
                model.addAttribute("content", Files.size(file) > 500_000 ? "(500KB 초과 파일은 표시하지 않습니다)" : Files.readString(file));
            } catch (IOException | RuntimeException e) {
                model.addAttribute("content", "(텍스트로 표시할 수 없는 파일입니다)");
            }
        }
        return "source";
    }

    /** 수집 원본(로그 등) 다운로드. 경로는 runs/ 아래 상대 경로다. */
    @GetMapping("/runs/{id}/artifact")
    public ResponseEntity<byte[]> artifact(@PathVariable long id, @RequestParam String path) throws IOException {
        Path root = collections.runDir(id);
        Path file = Files2.safeResolve(root.getParent(), path);
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + file.getFileName() + "\"").body(Files.readAllBytes(file));
    }

    @GetMapping("/runs/{id}/validation-log")
    public ResponseEntity<String> validationLog(@PathVariable long id) {
        return store.latestValidation(id).map(v -> ResponseEntity.ok().contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body(v.log() == null ? "" : v.log())).orElse(ResponseEntity.notFound().build());
    }
}
