# 과제: 우주 탐사 웹사이트

태양계와 탐사 임무를 탐색하고 행성을 비교하는 웹사이트를 구현하세요. 설계, 내부 구조, 구현 순서, 디자인과 도구·Skill 활용은 자유롭게 판단합니다. 아래 필수 기능, 기술 스택, 공통 데이터와 실행 계약만 지켜 주세요. 이 과제에 필요한 작업만 하고 범위를 넓히지 마세요.

## 기술 스택 (고정)

- 백엔드: Java 21, Spring Boot 4.2.0, Maven, Spring Data JPA, H2(파일 모드).
- 프론트엔드: `frontend/`의 React 19 + TypeScript + Vite, 테스트는 Vitest. 애니메이션·3D 표현은 선택 사항이며 필요하면 라이브러리를 추가할 수 있습니다.
- 고정된 의존성 버전을 바꾸지 마세요. 외부 API, 인증, 복잡한 3D, 천체 물리 시뮬레이션은 만들지 않습니다.

## 필수 기능

1. 몰입감 있는 우주 테마 메인 화면.
2. 태양계 8개 행성 목록과 상세.
3. 두 행성의 크기·질량·온도 등 특성 비교.
4. 주요 탐사 임무 목록과 상세.
5. 관심 행성 즐겨찾기 추가·제거와 저장(서버에 저장되어 새로고침·서버 재시작 후에도 유지).
6. 데스크톱과 모바일 반응형 화면.
7. 행성·탐사 데이터 API와 즐겨찾기 관리, 핵심 기능 테스트와 실제 연동.

## 공통 데이터

`src/main/resources/data/planets.json`과 `missions.json`이 공통 데이터입니다. 값을 바꾸지 말고 그대로 제공하세요. 데이터를 DB에 적재할지 파일에서 읽을지는 자유입니다.

## API 계약 (공통 검증에 사용)

- `GET /api/health` → 200
- `GET /api/planets` → 8개 행성 배열(`order` 오름차순). 각 항목은 공통 데이터의 모든 필드를 같은 이름·값으로 포함합니다.
- `GET /api/planets/{id}` → 행성, 없으면 404
- `GET /api/planets/compare?ids={id1},{id2}` → `{ "planets": [행성1, 행성2] }` (요청 순서), 행성이 정확히 2개가 아니거나 없는 id면 400 또는 404
- `GET /api/missions` → 전체 임무 배열, `GET /api/missions?planet={planetId}` → 해당 행성을 대상으로 하는 임무만. 각 항목은 공통 데이터의 모든 필드를 포함합니다.
- `GET /api/missions/{id}` → 임무, 없으면 404
- `GET /api/favorites` → `{ "planetIds": [...] }`
- `PUT /api/favorites/{planetId}` → 200 또는 204, 추가(중복 추가는 한 번만 유지). 없는 행성은 404.
- `DELETE /api/favorites/{planetId}` → 200 또는 204, 제거.

## 실행 계약

- `mvn package`가 `target/app.jar`를 만들고 `java -jar target/app.jar`가 8080 포트에서 API와 빌드된 프론트엔드(`/`)를 함께 제공합니다. 프론트엔드 빌드 결과는 `src/main/resources/static`에 출력됩니다(설정 제공).
- 백엔드 테스트는 `mvn test`, 프론트엔드 테스트는 `frontend`의 `npm test`로 실행합니다.
- `Dockerfile`과 `.metricfolio/`는 수정하지 마세요. 결과 실행과 공통 검증은 제공된 Dockerfile과 별도의 공통 테스트로 수행합니다.

완료하면 빌드와 테스트가 통과하는지 확인하고 작업을 마치세요.
