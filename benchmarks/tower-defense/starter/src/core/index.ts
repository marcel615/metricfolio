// 공통 검증이 사용하는 게임 코어 계약이다. 타입과 createGame 시그니처를 바꾸지 마세요.
// 내부 구현과 파일 구조는 자유롭게 설계합니다.

export type TowerType = 'arrow' | 'cannon';
export type EnemyType = 'grunt' | 'runner';
export type GameStatus = 'READY' | 'RUNNING' | 'PAUSED' | 'WON' | 'LOST';

export interface EnemyView {
  id: string;
  type: EnemyType;
  hp: number;
  maxHp: number;
  /** 칸 단위 연속 좌표 */
  x: number;
  y: number;
}

export interface TowerView {
  id: string;
  type: TowerType;
  x: number;
  y: number;
}

export interface GameSnapshot {
  status: GameStatus;
  /** 진행 중이거나 마지막으로 시작한 웨이브 번호. 시작 전에는 0 */
  wave: number;
  gold: number;
  baseHp: number;
  enemies: EnemyView[];
  towers: TowerView[];
}

export interface Game {
  /** 현재 상태의 복사본을 반환한다. */
  getState(): GameSnapshot;
  /** 설치에 성공하면 true, 규칙상 불가능하면 false를 반환한다. */
  placeTower(type: TowerType, x: number, y: number): boolean;
  start(): void;
  pause(): void;
  resume(): void;
  restart(): void;
  /** RUNNING 상태에서 dtMs만큼 시간을 진행한다. */
  update(dtMs: number): void;
}

export function createGame(): Game {
  throw new Error('Not implemented');
}
