// Spring Boot + React 과제의 공통 빌드·테스트·실행 단계.
import { existsSync, mkdirSync, readdirSync } from 'node:fs';
import {
  sh, background, waitForHttp, npmInstallCommand, hasTestScript, parseSurefire, parseJacocoCsv,
  parseVitestJson, parseVitestCoverage,
} from './lib.mjs';

const SRC = '/work/src';
const FE = `${SRC}/frontend`;
const OUT = '/work/out';
const MVN = 'mvn -B -ntp';
const JACOCO = 'org.jacoco:jacoco-maven-plugin:0.8.16';

/** 빌드·테스트를 수행하고 jar 경로를 반환한다. 실패하면 null. */
export async function buildAndTest(report) {
  mkdirSync(OUT, { recursive: true });
  let frontendOk = true;
  if (existsSync(`${FE}/package.json`)) {
    frontendOk = report.step('frontend-install', '프론트엔드 의존성 설치', 'build', await sh(npmInstallCommand(FE), { cwd: FE }));
    if (frontendOk) {
      report.staticAnalysis('frontend', 'tsc --noEmit', existsSync(`${FE}/tsconfig.json`) ? await sh('npx tsc --noEmit', { cwd: FE }) : null, 'tsconfig.json 없음');
      if (hasTestScript(FE)) {
        const r = await sh(`npx vitest run --reporter=json --outputFile=${OUT}/frontend-tests.json --coverage.enabled --coverage.reportOnFailure --coverage.provider=v8 --coverage.reporter=json-summary --coverage.include='src/**' --coverage.reportsDirectory=${OUT}/frontend-coverage`, { cwd: FE });
        report.step('frontend-tests', '프론트엔드 에이전트 테스트', 'agentTests', r);
        const c = parseVitestJson(`${OUT}/frontend-tests.json`);
        report.agentTests('frontend (Vitest)', c && { total: c.total, passed: c.passed, failed: c.failed, skipped: c.skipped }, !c || c.total === 0 ? 'NO_TESTS' : c.failed > 0 ? 'FAILED' : 'PASSED');
        report.coverage('frontend src/** 라인', 'Vitest v8', parseVitestCoverage(`${OUT}/frontend-coverage/coverage-summary.json`), '커버리지 보고서 없음');
      } else {
        report.agentTests('frontend (Vitest)', null, 'NO_TESTS');
        report.coverage('frontend src/** 라인', 'Vitest v8', null, 'test 스크립트 없음');
      }
      frontendOk = report.step('frontend-build', '프론트엔드 빌드', 'build', await sh('npm run build', { cwd: FE }));
    }
  } else {
    report.skip('frontend', '프론트엔드', 'build', 'frontend/package.json 없음');
  }
  report.staticAnalysis('backend', 'javac (Maven 컴파일)', null, '백엔드 정적 분석 도구는 공통 조건으로 고정하지 않음(컴파일 성공은 빌드 단계에서 확인)');

  // 테스트가 실패해도 커버리지 보고서를 만들도록 실패를 무시하고, 통과 여부는 surefire 결과로 판정한다.
  const tests = await sh(`${MVN} -Dmaven.test.failure.ignore=true ${JACOCO}:prepare-agent test ${JACOCO}:report`);
  const counts = parseSurefire(`${SRC}/target/surefire-reports`);
  report.step('backend-tests', '백엔드 에이전트 테스트', 'agentTests', tests, tests.code === 0 && !(counts?.failed > 0) ? 'PASSED' : 'FAILED');
  report.agentTests('backend (JUnit)', counts, !counts || counts.total === 0 ? 'NO_TESTS' : counts.failed > 0 ? 'FAILED' : 'PASSED');
  report.coverage('backend 라인 (src/main/java)', 'JaCoCo 0.8.16', parseJacocoCsv(`${SRC}/target/site/jacoco/jacoco.csv`), 'JaCoCo 보고서 없음');

  const pkg = await sh(`${MVN} -DskipTests package`);
  const packaged = report.step('package', '백엔드 패키징', 'build', pkg);
  const jar = `${SRC}/target/app.jar`;
  if (!packaged || !existsSync(jar)) return null;
  return { jar, frontendOk };
}

export function agentTestsPassed(report) {
  const relevant = report.result.agentTests;
  const any = relevant.some((t) => t.status === 'PASSED');
  const failed = relevant.some((t) => t.status === 'FAILED');
  return { ok: any && !failed, summary: relevant.map((t) => `${t.scope}: ${t.status}${t.total != null ? ` ${t.passed}/${t.total}` : ''}`).join(', ') };
}

/** 독립 작업 디렉터리에서 jar를 실행한다. */
export async function startJar(jar, runDir) {
  mkdirSync(runDir, { recursive: true });
  const proc = background(`java -jar ${jar} --server.port=8080`, { cwd: runDir });
  const ok = await waitForHttp('http://127.0.0.1:8080/api/health', 150_000);
  return { proc, ok };
}

export function listFiles(dir) {
  return existsSync(dir) ? readdirSync(dir) : [];
}
