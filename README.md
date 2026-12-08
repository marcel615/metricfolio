# Metricfolio

외부 AI 에이전트가 만든 분석을 로컬에서 저장하고 탐색하는 개인용 작업 공간입니다. Node.js 24 이상으로 프로젝트 루트에서 `npm start`를 실행하고 [Metricfolio](http://127.0.0.1:4732/)를 엽니다.

```sh
node cli.mjs submit examples/example.json
node cli.mjs list
npm test
```

CLI가 반환한 주소를 열거나 브라우저의 **JSON 가져오기**에서 파일을 선택할 수 있습니다. 보고서 목록에서 제목이나 그룹을 검색합니다. 같은 그룹에 보고서가 둘 이상 있으면 기준을 선택해 **비교**를 누릅니다. 외부 CLI로 제출한 보고서는 반환된 주소를 열거나 기존 페이지를 새로고침하면 보입니다.

## 에이전트 연결

Codex, Claude Code 등 셸을 사용할 수 있는 에이전트에 이 프로젝트 경로와 [AGENTS.md](AGENTS.md)를 알려 주세요. 앱에서도 **에이전트 연결 안내**를 열 수 있습니다. “두 기간의 지표를 계산해서 Metricfolio에서 비교할 수 있게 저장해 줘”처럼 요청하면 됩니다.

## 구성

Node.js HTTP 서버가 보고서를 검증하고 SQLite에 스냅샷을 보관합니다. 브라우저는 블록 순서와 너비에 따라 카드, 표, 막대·선 차트, 해석을 그립니다. 기본 저장 위치는 `data/metricfolio.sqlite`입니다. 환경 변수 `METRICFOLIO_DB`와 `METRICFOLIO_PORT`로 저장 위치와 포트를 바꿀 수 있습니다. 서버는 `127.0.0.1`에 바인딩합니다.

첫 연동에서는 Hansam 생산성 연구의 Claude Code 기본 조건과 Hansam v2.0.0 조건을 같은 그룹에 저장하고, QP-34 관찰 사례를 별도 그룹에 저장했습니다. 실제 연구 자료와 데이터베이스는 로컬 `data/`에서 관리합니다.
