// Metricfolio 타워 디펜스 공통 검증 테스트 (버전 1.0.0). 모든 비교군에 동일하게 적용한다.
// 테스트 이름의 [id]가 벤치마크 요구사항의 검증 항목과 연결된다.
import { describe, expect, it } from 'vitest';
import { createGame, type Game, type GameSnapshot } from '../core/index.ts';

const STEP = 50;

function run(game: Game, ms: number, stop?: (s: GameSnapshot) => boolean): GameSnapshot {
  for (let t = 0; t < ms; t += STEP) {
    game.update(STEP);
    const s = game.getState();
    if (stop?.(s)) return s;
  }
  return game.getState();
}

describe('metricfolio common', () => {
  it('[td-start] 초기 상태와 시작', () => {
    const game = createGame();
    const s = game.getState();
    expect(s).toMatchObject({ status: 'READY', wave: 0, gold: 100, baseHp: 10 });
    expect(s.enemies).toHaveLength(0);
    expect(s.towers).toHaveLength(0);
    game.start();
    expect(game.getState()).toMatchObject({ status: 'RUNNING', wave: 1 });
  });

  it('[td-placement] 설치 규칙과 비용', () => {
    const game = createGame();
    expect(game.placeTower('arrow', 2, 3)).toBe(false);
    expect(game.placeTower('arrow', 12, 0)).toBe(false);
    expect(game.placeTower('arrow', 2, 4)).toBe(true);
    expect(game.getState().gold).toBe(50);
    expect(game.placeTower('arrow', 2, 4)).toBe(false);
    expect(game.placeTower('cannon', 3, 5)).toBe(false);
    expect(game.placeTower('arrow', 3, 5)).toBe(true);
    const s = game.getState();
    expect(s.gold).toBe(0);
    expect(s.towers.map((t) => [t.type, t.x, t.y])).toEqual(expect.arrayContaining([['arrow', 2, 4], ['arrow', 3, 5]]));
  });

  it('[td-movement] 적이 경로를 따라 속도에 맞게 이동', () => {
    const game = createGame();
    game.start();
    const s = run(game, 1000);
    const lead = [...s.enemies].sort((a, b) => b.x - a.x)[0];
    expect(lead.type).toBe('grunt');
    expect(lead.y).toBeCloseTo(3, 1);
    expect(Math.abs(lead.x - 1.5)).toBeLessThanOrEqual(0.2);
    const turned = run(game, 3000);
    const first = turned.enemies.find((e) => e.id === lead.id)!;
    expect(first.x).toBeCloseTo(4, 1);
    expect(first.y).toBeLessThan(3);
  });

  it('[td-arrow-damage] 화살 타워 단일 피해 10', () => {
    const game = createGame();
    expect(game.placeTower('arrow', 2, 4)).toBe(true);
    game.start();
    const s = run(game, 3000, (x) => x.enemies.some((e) => e.hp < e.maxHp));
    const hit = s.enemies.filter((e) => e.hp < e.maxHp);
    expect(hit).toHaveLength(1);
    expect(hit[0].hp).toBe(30);
  });

  it('[td-cannon-damage] 대포 타워 피해 25', () => {
    const game = createGame();
    expect(game.placeTower('cannon', 2, 4)).toBe(true);
    game.start();
    const s = run(game, 3000, (x) => x.enemies.some((e) => e.hp < e.maxHp));
    const hit = s.enemies.filter((e) => e.hp < e.maxHp);
    expect(hit.length).toBeGreaterThanOrEqual(1);
    expect(hit[0].hp).toBe(15);
  });

  it('[td-reward] 처치 보상', () => {
    const game = createGame();
    game.placeTower('arrow', 2, 4);
    game.start();
    const s = run(game, 10_000, (x) => x.gold > 50);
    expect(s.gold).toBe(60);
  });

  it('[td-enemy-types] 적 2종의 체력', () => {
    const game = createGame();
    game.start();
    const seen = new Map<string, number>();
    run(game, 60_000, (s) => {
      for (const e of s.enemies) seen.set(e.type, e.maxHp);
      return seen.has('runner') && seen.has('grunt');
    });
    expect(seen.get('grunt')).toBe(40);
    expect(seen.get('runner')).toBe(25);
  });

  it('[td-waves] 웨이브 진행과 기지 피해', () => {
    const game = createGame();
    game.start();
    const s = run(game, 60_000, (x) => x.wave >= 2);
    expect(s.wave).toBe(2);
    expect(s.baseHp).toBe(4);
  });

  it('[td-defeat] 기지 체력 0이면 패배하고 진행 중지', () => {
    const game = createGame();
    game.start();
    const s = run(game, 180_000, (x) => x.status === 'LOST');
    expect(s.status).toBe('LOST');
    expect(s.baseHp).toBeLessThanOrEqual(0);
    game.update(1000);
    expect(game.getState()).toEqual(s);
  });

  it('[td-pause] 일시정지와 재개', () => {
    const game = createGame();
    game.start();
    run(game, 1000);
    game.pause();
    const paused = game.getState();
    expect(paused.status).toBe('PAUSED');
    game.update(1000);
    expect(game.getState()).toEqual(paused);
    game.resume();
    expect(game.getState().status).toBe('RUNNING');
    const after = run(game, 500);
    expect(after.enemies[0].x).not.toBe(paused.enemies[0].x);
  });

  it('[td-restart] 재시작하면 초기 상태', () => {
    const game = createGame();
    game.placeTower('arrow', 2, 4);
    game.start();
    run(game, 5000);
    game.restart();
    const s = game.getState();
    expect(s).toMatchObject({ status: 'READY', wave: 0, gold: 100, baseHp: 10 });
    expect(s.enemies).toHaveLength(0);
    expect(s.towers).toHaveLength(0);
  });
});
