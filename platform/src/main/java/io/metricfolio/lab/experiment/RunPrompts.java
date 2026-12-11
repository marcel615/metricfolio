package io.metricfolio.lab.experiment;

/** 에이전트에 전달하는 공통 실행 프롬프트. Skill 활용 지침은 개별 TASK.md가 아닌 이 공통 프롬프트에 둔다. */
public final class RunPrompts {

    private static final String SKILLS = """
            과제 수행 과정에서 설계, 구현, 테스트, 리뷰 등에 필요한 Skill을 적절히 선택하고 활용하세요.

            사용하는 Skill의 절차를 준수하고, 해당 작업에 필요한 참조 문서와 기술별 지침을 충분히 확인하여 적용하세요.""";

    private RunPrompts() {
    }

    /** 결과물 작업 공간에서 직접 실행할 때 전달하는 기본 프롬프트. 실행 표식과 경로를 넣지 않는다. */
    public static String direct() {
        return "TASK.md에 정의된 과제를 수행하세요.\n\n" + SKILLS;
    }

    /** 다른 디렉터리에서 실행할 때의 프롬프트. 첫 줄의 실행 표식과 결과물 작업 공간 경로로 세션을 연결한다. */
    public static String external(String marker, String workspaceHostPath) {
        return "[Metricfolio run " + marker + "]\n결과물 작업 공간 " + workspaceHostPath
                + "의 TASK.md에 정의된 과제를 수행하고, 해당 작업 공간에 결과물을 저장하세요.\n\n" + SKILLS;
    }

    /** 표식이 없는 이전 실행(수동 연결)의 프롬프트. */
    public static String legacy(boolean linkedExternal, String workspaceHostPath) {
        return (linkedExternal ? "결과물 작업 공간 " + workspaceHostPath + "의 TASK.md에 정의된 과제를 수행하고, 해당 작업 공간에 결과물을 저장하세요."
                : "이 작업 공간의 TASK.md에 정의된 과제를 수행하세요.")
                + " 별도 CLI 세션을 시작하면 작업 공간의 .metricfolio/delegated-sessions.jsonl에 agent, cwd, sessionId를 JSON 한 줄로 기록하세요.";
    }

    public static final String REVIEW_REQUEST = "첨부한 평가 패키지의 REVIEW_INSTRUCTIONS.md에 따라 평가하고 JSON 결과를 작성해 주세요.";
}
