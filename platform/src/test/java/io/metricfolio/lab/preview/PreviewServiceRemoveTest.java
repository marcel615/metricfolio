package io.metricfolio.lab.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.metricfolio.lab.docker.DockerCli;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 실행 삭제·초기화가 결과물 컨테이너와 이미지를 실행 ID 이름 기준으로만 정확히 지우는지 검증한다. */
class PreviewServiceRemoveTest {

    static class FakeDocker extends DockerCli {
        final List<List<String>> calls = new ArrayList<>();
        String images = "";
        boolean failImageRemoval;

        @Override
        public Result run(long timeoutSeconds, String... args) {
            calls.add(List.of(args));
            if (args[0].equals("images")) {
                return new Result(0, images, false);
            }
            if (args[0].equals("image") && failImageRemoval) {
                return new Result(1, "in use", false);
            }
            return new Result(0, "", false);
        }

        @Override
        public boolean available() {
            return true;
        }
    }

    @Test
    void removesContainerAndEveryImageOfTheRunOnlyWithCleanNames() {
        var docker = new FakeDocker();
        // docker는 이미지 이름을 줄바꿈으로 구분해 출력한다. 이름에 줄바꿈이 섞이면 -f 삭제가 조용히 아무것도 지우지 않는다.
        docker.images = "metricfolio-run9002:c2\nmetricfolio-run9002:c3\nmetricfolio-run90021:c1\n";
        var service = new PreviewService(null, null, null, null, docker);

        service.remove(9002);

        assertThat(docker.calls).contains(List.of("rm", "-f", "metricfolio-preview-run9002"),
                List.of("image", "rm", "-f", "metricfolio-run9002:c2"), List.of("image", "rm", "-f", "metricfolio-run9002:c3"));
        assertThat(docker.calls).doesNotContain(List.of("image", "rm", "-f", "metricfolio-run90021:c1"));
        assertThat(docker.calls.stream().flatMap(List::stream)).noneMatch(a -> a.contains("\n"));
    }

    @Test
    void failedImageRemovalIsReportedInsteadOfSilentlySucceeding() {
        var docker = new FakeDocker();
        docker.images = "metricfolio-run7:c1\n";
        docker.failImageRemoval = true;
        var service = new PreviewService(null, null, null, null, docker);

        assertThatThrownBy(() -> service.remove(7)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("결과물 이미지를 정리하지 못했습니다");
    }
}
