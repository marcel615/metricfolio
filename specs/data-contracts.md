# 데이터 및 교환 계약

## 저장과 실행 식별

물리 스키마의 원본은 PostgreSQL에 적용하는 [Flyway 마이그레이션](../platform/src/main/resources/db/migration/)이다. 이 문서는 실행·수집·평가가 서로 연결되는 의미를 정의한다.

- `experiment`는 `experiment_benchmark`를 통해 과제에 연결되고 `comparison_group`에 실행 조건을 보존한다. `run`은 조건·과제·회차로 구분되며, 준비 당시 과제 버전과 내용 해시 및 독립 리뷰에 쓰는 제출물 ID(`blind_id`)를 기록한다.
- 실행별 `collection`은 새 수집 시마다 추가된다. 파일에는 소스 스냅샷과 보관한 로그가 있고, DB에는 스냅샷 경로·측정값·수집 출처가 있다. 복사한 로그는 SHA-256으로 식별하며 원본 로그를 변경하지 않는다. 원래 로그를 지워도 보관된 사본은 근거로 남는다.
- `validation`은 검증한 수집본에, `ai_review`와 `user_code_evaluation`은 평가한 수집본이 있으면 그 수집본에 연결한다. 사용자 결과물 평가(`user_evaluation`)는 실행 단위 이력이다. 재수집 시 이전 검증과 평가를 새 수집본의 결과로 해석하지 않는다. 기존 레코드의 수집본 참조가 비어 있을 수 있다.
- `run_agent_session`은 실행별 수동 연결 정보를 저장한다. `collected_agent_session`으로 확인된 메인 세션과 독립 위임 세션을 에이전트·세션 ID 기준으로 실행 하나에 귀속한다. 같은 실행에서 다시 사용할 수 있다.

## 공통 검증 결과

[공통 검증 도구](../benchmarks/_toolchains/lib.mjs)는 `metricfolio.validation.v1` 결과에 설치·빌드·테스트·실행 단계, 에이전트 작성 테스트와 커버리지(Vitest v8·JaCoCo), 정적 분석(`tsc --noEmit`), 개별 공통 판정을 기록한다. 공통 검증 실행기는 마지막 `MF_VALIDATION_RESULT <json>` 줄로 플랫폼에 결과를 전달한다.

과제 정의의 요구사항에 연결된 검사 중 실패가 하나라도 있으면 `미충족`, 모두 통과하면 `충족`이다. 연결이 없거나 실패 없이 미실행 항목이 남으면 `미검증`이다. 요구사항 충족률의 분모에는 미검증을 포함한 전체 요구사항을 사용한다. [ValidationSummaryTest](../platform/src/test/java/io/metricfolio/lab/validation/ValidationSummaryTest.java)에서 미실행·미연결 처리를 확인할 수 있다.

## 독립 AI 리뷰

평가 패키지 ZIP은 `source/`, `TASK.md`, `verification.json`, `REVIEW_INSTRUCTIONS.md`, `response-template.json`을 제공한다. 실행 조건 및 에이전트 식별용 파일·경로(`AGENTS.md`, `CLAUDE.md`, `.claude/`, `.codex/`, `.metricfolio/` 등)는 패키지에서 제외한다. 소스 텍스트에 남은 식별 정보는 자동으로 지우지 않는다. 채점 앵커와 입력 예시는 패키지 및 [ReviewContract](../platform/src/main/java/io/metricfolio/lab/review/ReviewContract.java)를 따른다.

| 입력 | 현재 가져오기 계약 |
| --- | --- |
| `schema` | `metricfolio.review.v1` |
| `submissionId`, `snapshotId` | 평가 패키지의 두 값을 유지한다. 제출물 ID는 실행과 일치해야 하며 스냅샷 ID는 그 실행의 수집본을 가리켜야 한다. 다운로드 후 재수집했어도 리뷰는 평가한 수집본에 연결된다. |
| `reviewer` | `model` 필수, `reasoningEffort` 선택. 같은 실험에서는 같은 리뷰 모델·추론 강도·기준을 사용하는 것을 권장한다. |
| `scores` | `architecture`, `separationOfConcerns`, `conventions`, `maintainability`, `testQuality` 각각에 1~5 정수 `score`, 비어 있지 않은 `rationale`, 유효한 `path` 문자열을 가진 `evidence` 하나 이상이 필요하다. 근거의 `lines`, `note`는 선택이다. 실제 패키지에 경로가 존재하는지는 검사하지 않는다. |
| `summary` | 선택. 서로 다른 점수는 합산하지 않는다. |

`reviewer.model`, `rationale`, 근거의 `path`는 앞뒤 공백을 제거한 뒤 값이 남아 있어야 하며, 첫 글자가 `<`이면 자리표시자로 처리한다.

잘못된 입력은 오류와 원본을 거부 이력으로 보존하며 유효한 리뷰로 집계하지 않는다. [ReviewService](../platform/src/main/java/io/metricfolio/lab/review/ReviewService.java)에서 입력 확인과 수집본 연결을 관리한다.
