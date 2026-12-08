# Metricfolio 에이전트 연결

사용자가 분석 결과를 보여 달라고 하면 데이터를 읽어 분석하고, 보고서를 JSON으로 작성합니다. 목적에 맞춰 블록 종류, 순서, 너비를 정하고 출처와 해석의 한계를 남깁니다.

1. `examples/example.json` 또는 실행 중인 앱의 `GET /api/v1/example`을 참고합니다.
2. 프로젝트 루트에서 `npm start`로 앱을 실행합니다. 기본 주소는 `http://127.0.0.1:4732/`입니다.
3. `node cli.mjs submit <report.json>`을 실행하고 반환된 `url`을 사용자에게 제공합니다. 여러 파일은 각각 독립적으로 저장됩니다.
4. `node cli.mjs list`, `node cli.mjs show <id>`, `node cli.mjs compare <baseline-id> <target-id>`로 결과를 확인합니다. 비교 주소는 `/?report=<target-id>&baseline=<baseline-id>`입니다.

## 보고서 v1

- 필수 항목은 `version: 1`, `id`, `series`, `title`, `blocks`입니다. ID와 그룹은 소문자 ASCII 문자, 숫자, 하이픈으로 1~80자를 사용하며 문자나 숫자로 시작합니다. 선택 항목은 `summary`와 `source: { label, url }`입니다. 출처 URL은 HTTP(S)를 사용합니다.
- 블록은 1~30개입니다. 각 블록에 `type`과 `title`이 필요합니다. `span: "half"`를 지정하면 넓은 화면에서 반쪽 너비로 표시됩니다. 기본은 `full`입니다.
- `metrics`는 `items: [{key, label, value, unit}]`으로 카드 1~12개를 표시합니다. 키는 보고서 내에서 유일한 ID이고, 단위가 없으면 빈 문자열을 사용합니다.
- `table`은 `columns: ["열"]`과 `rows: [[값]]`를 받습니다. 최대 20열과 500행이며 모든 행이 열 수와 일치해야 합니다. 셀은 문자열, 숫자, 불리언, null을 지원합니다.
- `bar`, `line`은 `unit`과 `points: [{label, value}]`로 1~50개의 점을 지정합니다. `text`의 `body`는 일반 텍스트입니다.
- 수치는 안전 정수 범위 내의 유한한 JSON 숫자입니다. 소수도 허용하며 미측정은 null로 표시합니다. 스냅샷 간 비교는 같은 그룹 안에서 키와 단위가 일치하는 지표만 대상으로 합니다. `%`의 차이는 퍼센트포인트입니다.

## HTTP API

`POST /api/v1/reports`에 최대 2 MiB의 UTF-8 JSON을 제출합니다. `Content-Type: application/json`을 사용합니다. 성공하면 `{id, url}`을 반환합니다. 신규 저장은 201, 동일한 ID와 JSON 내용의 재제출은 200, 기존 ID를 재사용한 다른 내용은 409입니다. 새 측정에는 새 ID를 사용합니다.

`GET /api/v1/reports`로 목록, `GET /api/v1/reports/<id>`로 상세, `GET /api/v1/compare?baseline=<id>&target=<id>`로 비교를 읽습니다. `GET /agent`에서도 이 지침을 확인할 수 있습니다.

앱 코드를 수정하면 `npm test`로 저장과 비교 계약을 확인합니다.
