package io.metricfolio.lab.review;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 독립 GPT 리뷰의 평가 항목·채점 앵커와 결과 JSON 계약(metricfolio.review.v1). */
public final class ReviewContract {

    public static final String SCHEMA = "metricfolio.review.v1";

    public record Criterion(String key, String title, String question, Map<Integer, String> anchors) {
    }

    public static final List<Criterion> CRITERIA = List.of(
            new Criterion("architecture", "아키텍처 및 구조",
                    "모듈·계층·패키지 구조가 과제 규모와 요구에 맞고 의존 방향이 일관적인가?",
                    anchors("구조가 없거나 한 파일·한 계층에 모든 책임이 섞여 있다",
                            "구조 의도는 보이나 의존이 뒤엉키거나 일관성이 부족하다",
                            "기본 계층·모듈 구분은 있으나 경계가 일부 흐리다",
                            "경계와 의존 방향이 명확하고 규모에 맞게 단순하다",
                            "구조가 요구를 정확히 반영하며 변경 지점이 잘 격리되어 있다")),
            new Criterion("separationOfConcerns", "책임 분리",
                    "도메인 로직·상태·입출력(API·UI·저장)이 분리되어 있고 각 단위가 하나의 책임을 갖는가?",
                    anchors("도메인 로직이 UI·컨트롤러·저장 코드에 흩어져 있다",
                            "분리 시도는 있으나 핵심 로직이 여러 곳에 중복·혼재한다",
                            "주요 로직은 분리되었으나 일부 책임이 섞여 있다",
                            "도메인 로직과 표현·입출력이 명확히 분리되어 있다",
                            "책임이 정교하게 분리되어 로직을 독립적으로 이해·테스트할 수 있다")),
            new Criterion("conventions", "기술·프레임워크 관례",
                    "사용한 언어·프레임워크(Spring Boot, React, TypeScript, Vite 등)의 관례와 관용 표현을 따르는가?",
                    anchors("프레임워크 관례를 무시하거나 오용해 동작·유지보수에 문제가 있다",
                            "관례를 여러 곳에서 어긋나게 사용한다",
                            "대체로 관례를 따르나 비관용적인 부분이 있다",
                            "관례와 관용 표현을 일관되게 따른다",
                            "관례를 정확히 활용해 코드가 간결하고 자연스럽다")),
            new Criterion("maintainability", "가독성 및 유지보수성",
                    "이름·함수 크기·중복·오류 처리·타입 사용이 읽고 바꾸기 쉬운가?",
                    anchors("읽기 어렵고 중복·매직 값·긴 함수가 많다",
                            "이해는 가능하나 변경 시 여러 곳을 고쳐야 한다",
                            "보통 수준의 가독성으로 일부 개선 여지가 있다",
                            "이름과 구조가 명확하고 변경이 쉽다",
                            "매우 읽기 쉽고 일관되며 변경 영향이 작다")),
            new Criterion("testQuality", "테스트 설계 및 품질",
                    "핵심 로직을 의미 있는 경계·예외 사례로 검증하고 테스트가 독립적이며 읽기 쉬운가?",
                    anchors("테스트가 없거나 의미 없는 테스트만 있다",
                            "일부 경로만 형식적으로 검증한다",
                            "주요 정상 경로를 검증하나 경계·예외가 부족하다",
                            "핵심 로직의 정상·경계·예외를 적절히 검증한다",
                            "테스트가 요구사항을 명확히 문서화하고 견고하며 유지보수하기 쉽다")));

    private ReviewContract() {
    }

    private static Map<Integer, String> anchors(String... texts) {
        Map<Integer, String> m = new LinkedHashMap<>();
        for (int i = 0; i < texts.length; i++) {
            m.put(i + 1, texts[i]);
        }
        return m;
    }

    public static List<String> keys() {
        return CRITERIA.stream().map(Criterion::key).toList();
    }
}
