# Tower Defense 에셋

이 폴더의 에셋은 과제 수행에 **자유롭게 선택·가공·조합하거나 사용하지 않아도 되며**, 직접 제작해도 됩니다. 외부 웹사이트에서 이미지·그래픽을 내려받거나 직접 참조하는 것은 금지합니다. 사용할 파일은 빌드 결과(`dist/`)에 포함해 외부 주소 없이 동작해야 합니다.

- 출처·저작자: [Kenney](https://kenney.nl/) (Kenney Vleugels, kenney.nl)
- 라이선스: **CC0 1.0** — 저작자 표시 의무 없음. 각 팩 폴더의 `License.txt`를 원본 그대로 보존했습니다. 안내는 `LICENSE.txt`를 보세요.
- 수정 여부: 파일 내용은 **수정하지 않았습니다**. 압축 해제와 `kenney/<팩 id>/` 폴더 정리만 했고, 팩 전체가 아니라 과제에 쓸 만한 PNG·폰트·`License.txt` 등 일부만 골라 넣었습니다(원본 팩에는 더 많은 파일이 있고 `catalog.json`의 `files`가 이 폴더에 든 개수입니다). 텍스트 파일(`License.txt`, `Tilesheet.txt`)은 줄바꿈만 정규화됐을 수 있습니다. `previews/*.png`는 이 저장소에서 팩의 PNG를 한눈에 보도록 만든 목록 이미지입니다.
- 파일 목록·개수는 `catalog.json`에 있습니다.

## 팩

| 팩 | 출처 | 내용 | 스프라이트 크기 | 목록 이미지 |
| --- | --- | --- | --- | --- |
| Tower Defense (Top-Down) | [kenney.nl/assets/tower-defense-top-down](https://kenney.nl/assets/tower-defense-top-down) | 지형 타일(잔디·모래·흙·돌), 포탑 기반·포신, 적 차량·항공기, 투사체, 불꽃, 숫자 | 64×64 (`PNG/Default size/towerDefense_tile001…299.png`, 합본 `Tilesheet/`) | `previews/tower-defense-top-down.png` |
| Top-down Tanks Remastered | [kenney.nl/assets/top-down-tanks-remastered](https://kenney.nl/assets/top-down-tanks-remastered) | 탱크 차체·포신·궤도, 총알, 폭발·연기, 나무·도로 타일 | 차체 약 38×38 (`PNG/Default size/`) | `previews/top-down-tanks-remastered.png` |
| Tiny Dungeon | [kenney.nl/assets/tiny-dungeon](https://kenney.nl/assets/tiny-dungeon) | 던전 타일, 캐릭터·몬스터, 아이템 | 16×16 (`Tiles/tile_0000…0131.png`, 합본 `Tilemap/`) | `previews/tiny-dungeon.png` |
| Particle Pack | [kenney.nl/assets/particle-pack](https://kenney.nl/assets/particle-pack) | 연기·불꽃·스파크·별·마법 등 투명 파티클 | 512×512 (`PNG (Transparent)/`) | `previews/particle-pack.png` |
| UI Pack | [kenney.nl/assets/ui-pack](https://kenney.nl/assets/ui-pack) | 버튼·체크·슬라이더·화살표·아이콘, 폰트(`Font/*.ttf`) | 다양 (`PNG/<색상>/Default`) | `previews/ui-pack.png` |

경로는 모두 `kenney/<팩 id>/` 아래입니다. 파일명에 공백·괄호가 있는 폴더(`Default size`, `PNG (Transparent)`)가 있으므로 번들러에서 URL 인코딩에 주의하세요.

## 사용 메모

- 타워 디펜스 팩의 타일은 64px 격자라 맵 격자를 64px 배수로 잡으면 그대로 맞습니다.
- 목록 이미지의 캡션은 파일명입니다. 어떤 스프라이트가 포탑·적·투사체인지는 목록 이미지로 직접 골라 쓰세요.
