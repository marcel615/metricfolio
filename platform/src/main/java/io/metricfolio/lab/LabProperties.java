package io.metricfolio.lab;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 실행 환경 설정.
 *
 * @param home 플랫폼이 작업 공간·수집 자료를 저장하는 경로(컨테이너 안 경로)
 * @param hostHome 같은 위치의 호스트 경로. 에이전트가 사용하는 작업 공간 경로와 로그의 cwd 대조에 사용한다. 비어 있으면 home을 사용한다.
 * @param codexSessionsDir Codex 세션 로그 디렉터리(~/.codex/sessions). 비어 있으면 수집하지 않는다.
 * @param claudeProjectsDir Claude Code 프로젝트 로그 디렉터리(~/.claude/projects). 비어 있으면 수집하지 않는다.
 * @param dockerNetwork 결과물 미리보기 전용 네트워크. 플랫폼은 연결하지 않으며 준비 확인은 결과물 컨테이너의 네트워크 이름공간에서 한다.
 */
@ConfigurationProperties("metricfolio")
public record LabProperties(
        Path home,
        String hostHome,
        Path benchmarksDir,
        String codexSessionsDir,
        String claudeProjectsDir,
        String dockerNetwork,
        String publicHost,
        int previewPortStart,
        int previewPortEnd,
        int validationTimeoutMinutes) {

    public Path homePath() {
        return home.toAbsolutePath().normalize();
    }

    /** 플랫폼 경로를 사용자·에이전트가 보는 호스트 경로로 바꾼다. */
    public String toHostPath(Path containerPath) {
        String relative = homePath().relativize(containerPath.toAbsolutePath().normalize()).toString().replace('\\', '/');
        String base = hostHome == null || hostHome.isBlank() ? homePath().toString() : hostHome;
        base = base.replace('\\', '/');
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return relative.isEmpty() ? base : base + "/" + relative;
    }

    public boolean hasDockerNetwork() {
        return dockerNetwork != null && !dockerNetwork.isBlank();
    }
}
