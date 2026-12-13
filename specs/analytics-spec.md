# 개발 효율성 측정 계약

모든 값은 수집한 로그에서 계산하며 추정하거나 수동으로 입력하지 않는다. 계산할 수 없으면 `미수집`이다. 화면에는 에이전트 작업 시간(`N분 M초`), 토큰, 구독 사용률만 표시한다. 전체 경과 시간·사용자 개입 수·재작업 수와 과정 분석(Skill·도구 호출·하위 에이전트 위임 집계)은 신뢰해서 비교하기 어렵거나 비교 판단에 도움이 되지 않아 화면에서 제외했지만, 이미 수집한 원본 측정값(`metrics_json`의 `time.elapsedSeconds`, `interaction`, `process`)에는 계속 기록해 과거 자료와 재수집 결과의 호환을 유지한다.

| 항목 | 정의 |
| --- | --- |
| 에이전트 작업 시간 (비교 기준) | 사용자 요청부터 에이전트가 그 요청을 끝낼 때까지(Codex `task_complete`/`turn_aborted`. 사용자가 시작한 턴은 `task_started`의 `turn_trigger`가 `user`(현재 Codex)·`composer`·`exec`(이전 Codex)인 것이다. 중단된 사용자 턴을 이어받는 `daemon_recovery` 턴도 같은 요청의 작업이므로 포함한다(재작업으로 세지 않는다). 자동 검토(`guardian_review`)는 제외하고, 알 수 없는 trigger의 턴은 제외했다는 경고를 남긴다. trigger가 없는 이전 형식의 턴은 사용자 턴으로 본다. Claude Code 도구 호출을 기다리지 않는 최종 응답(`end_turn`, `max_tokens` 등)·API 오류나 사용량 한도로 기록된 응답·사용자 중단) 구간들의 합집합(화면 표시는 분·초, 1시간 이상도 분으로 환산). 백그라운드 작업 완료 알림으로 에이전트가 다시 일한 구간도 포함한다. 사용자가 다음 입력을 하기까지의 대기는 제외한다. 실행 중 권한 승인 대기는 구분할 수 없어 포함되며 한계로 표시한다. |
| 토큰 | Codex: 세션의 누적 `total_token_usage`(입력, 캐시 입력, 출력, 추론). Claude Code: 메시지 ID로 중복을 제거한 `usage` 합(입력, 캐시 생성, 캐시 읽기, 출력), 하위 에이전트 로그 포함. 제공자마다 정의가 달라 화면에 정의를 함께 표시한다. |
| 구독 사용률 (5시간·주간) | 측정 구간에서 처음 관측한 값이 시작값, 마지막 값이 종료값, 차이가 변화량(%p). 측정 중 사용률 창이 초기화되었거나 값이 줄면 `비교 불가`. Codex는 세션 로그의 `rate_limits`, Claude Code는 작업 공간에 설정한 statusLine 기록 중 측정 구간(첫 프롬프트~마지막 완료, 앞뒤 60초) 안의 표본에서 얻는다. Claude Code를 비대화형(`claude -p`)으로 실행하면 statusLine이 실행되지 않아 `미수집`이다. |

## 계산 및 표시 경계

- 시간은 `time.agentWorkSeconds`에 초 단위로 저장한다. 위임 시 메인 실행의 시간에는 별도 위임 세션의 프롬프트를 합산하지 않는다. 공급자별 토큰 합계와 세션별 구독 사용률을 표시한다.
- Codex의 입력은 캐시 입력을 포함하고 출력은 추론 토큰을 포함한다. Claude Code의 입력은 캐시 생성·읽기와 분리하고 추론은 출력에 포함한다.
- 사용률의 시작·종료 관측값이 같은 표본이면 변화량은 0%p로 계산한다. 재설정 시각이 양쪽에 존재하고 120초를 초과해 달라지거나 종료 사용률이 감소하면 비교 불가로 처리한다. Claude Code statusLine 표본의 ±60초 범위는 첫 사용자 입력 및 마지막 완료 시각을 모두 확인할 수 있을 때 적용한다.

[수집 및 호스트 운영 안내](../docs/lab.md#windows-자동-세션-수집) · [MetricsBuilder](../platform/src/main/java/io/metricfolio/lab/collect/MetricsBuilder.java) · [LogParserTest](../platform/src/test/java/io/metricfolio/lab/collect/LogParserTest.java)
