# 과제: 도시 교통 시뮬레이터

가상 도로망의 차량과 신호등을 제어하는 웹 시뮬레이터를 구현하세요. 설계, 내부 구조, 분석 로직의 배치, 구현 순서, 디자인과 도구·Skill 활용은 자유롭게 판단합니다. 아래 필수 기능, 고정 규칙, 기술 스택과 실행 계약만 지켜 주세요. 이 과제에 필요한 작업만 하고 범위를 넓히지 마세요.

## 기술 스택 (고정)

- 백엔드: Java 21, Spring Boot 4.2.0, Maven, Spring Data JPA, H2(파일 모드). 시뮬레이션 핵심 상태·계산·생명주기는 서버가 관리합니다.
- 프론트엔드: `frontend/`의 React 19 + TypeScript + Vite, 테스트는 Vitest. 프론트엔드는 API로 제어하고 시각화합니다.
- 고정된 의존성 버전을 바꾸지 마세요. 실제 지도, 복잡한 경로 탐색·물리 엔진·AI 신호 최적화, 인증, 필수 3D, 별도 Python 서비스는 만들지 않습니다. 실시간 갱신 방식(폴링 등)은 자유입니다.

## 필수 기능

1. 고정 교차로 4개, 차량 생성·이동·정차·도착, 적색·녹색 신호 제어.
2. 차량 생성 빈도와 신호 주기 설정, 시작·일시정지·초기화.
3. 평균 대기 시간·통과 차량 수·혼잡도 계산, 2D 차량 이동과 신호 표시, 통계 차트.
4. 시뮬레이션 조건과 결과의 저장·조회.
5. 핵심 로직 자동화 테스트.

## 고정 규칙

- 도로망: 동서 방향 도로 2개(y = 1, y = 2)와 남북 방향 도로 2개(x = 1, x = 2)가 교차해 교차로 4개 I1(1,1), I2(2,1), I3(1,2), I4(2,2)를 만듭니다. 도로는 0부터 3까지입니다.
- 차량: 동쪽 방향(`EAST`) 차량은 각 동서 도로의 x = 0에서 생성되어 x = 3에 도착하고, 남쪽 방향(`SOUTH`) 차량은 각 남북 도로의 y = 0에서 생성되어 y = 3에 도착합니다. 진입점은 4개입니다. 속도는 틱당 0.1이며 도착한 차량은 사라집니다.
- 생성: 틱 t(1 이상)가 `spawnIntervalTicks`의 배수이면 진입점마다 차량 1대를 생성합니다.
- 신호: 모든 교차로가 같은 주기를 사용합니다. `t mod (greenTicks + redTicks) < greenTicks`이면 동서 방향 `GREEN`·남북 방향 `RED`, 그 외에는 동서 `RED`·남북 `GREEN`입니다.
- 정차: 진행 방향 신호가 `RED`인 교차로에 진입하기 전에 정차하고(정지선 위치는 자유), 앞 차량과 겹치지 않게 대기합니다. 정차한 틱마다 차량의 대기 시간이 1틱 늘어납니다.
- 통계: `spawned`(생성 수), `arrived`(도착 수 = 통과 차량 수), `active`(현재 차량 수), `averageWaitTicks`(도착 차량의 대기 틱 평균, 도착 0이면 0), `congestion`(현재 차량 중 정차 차량 비율, 차량이 없으면 0).
- 실행 중(`RUNNING`)에는 서버가 실제 시간 1초에 10틱씩 진행합니다.

## API 계약 (공통 검증에 사용)

모든 JSON 필드 이름은 아래와 같습니다. 추가 필드는 자유입니다.

- `GET /api/health` → 200
- `POST /api/simulations` `{ "spawnIntervalTicks": 10, "greenTicks": 30, "redTicks": 30 }` → 201, 시뮬레이션 상태. 모든 값은 1 이상의 정수이며 아니면 400.
- 시뮬레이션 상태: `{ "id", "status": "READY|RUNNING|PAUSED", "tick", "config": { "spawnIntervalTicks", "greenTicks", "redTicks" }, "intersections": [{ "id", "x", "y", "eastWest": "GREEN|RED", "northSouth": "GREEN|RED" }], "vehicles": [{ "id", "direction": "EAST|SOUTH", "x", "y", "state": "MOVING|STOPPED", "waitTicks" }], "stats": { "spawned", "arrived", "active", "averageWaitTicks", "congestion" } }`
- `GET /api/simulations/{id}` → 200 상태, 없으면 404
- `POST /api/simulations/{id}/start`, `/pause`, `/reset` → 200 상태. 초기화는 설정을 유지하고 틱·차량·통계를 처음 상태(`READY`)로 되돌립니다.
- `POST /api/simulations/{id}/step` `{ "ticks": n }` → 200 상태. 상태와 무관하게 정확히 n틱을 즉시 진행합니다(검증용 결정적 진행).
- `PUT /api/simulations/{id}/config` `{ "spawnIntervalTicks", "greenTicks", "redTicks" }` → 200 상태. 이후 틱부터 적용합니다.
- `POST /api/simulations/{id}/results` → 201 `{ "id", "simulationId", "tick", "config", "stats", "savedAt" }` (현재 시점의 결과 저장)
- `GET /api/results` → 저장 결과 목록, `GET /api/results/{id}` → 저장 결과, 없으면 404. 저장 결과는 서버 재시작 후에도 유지됩니다.

## 실행 계약

- `mvn package`가 `target/app.jar`를 만들고 `java -jar target/app.jar`가 8080 포트에서 API와 빌드된 프론트엔드(`/`)를 함께 제공합니다. 프론트엔드 빌드 결과는 `src/main/resources/static`에 출력됩니다(설정 제공).
- 백엔드 테스트는 `mvn test`, 프론트엔드 테스트는 `frontend`의 `npm test`로 실행합니다.
- `Dockerfile`과 `.metricfolio/`는 수정하지 마세요. 결과 실행과 공통 검증은 제공된 Dockerfile과 별도의 공통 테스트로 수행합니다.

완료하면 빌드와 테스트가 통과하는지 확인하고 작업을 마치세요.
