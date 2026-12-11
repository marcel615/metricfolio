# 3D Interior Planner 에셋

이 폴더의 에셋은 과제 수행에 **자유롭게 선택·가공·조합하거나 사용하지 않아도 되며**, 직접 제작해도 됩니다. 외부 웹사이트에서 이미지·3D 모델·그래픽을 내려받거나 직접 참조하는 것은 금지합니다.

- 출처: [Poly Haven](https://polyhaven.com/) — 에셋마다 공식 페이지 URL을 아래에 적었습니다.
- 라이선스: **CC0 1.0**(저작자 표시 의무 없음). 전문과 안내는 `LICENSE.txt`를 보세요.
- 수정 여부: 다운로드한 glTF·텍스처는 **수정하지 않았습니다**(압축 해제와 폴더 정리만). `previews/*.png`는 이 저장소에서 Three.js로 새로 렌더링한 미리보기입니다.
- 형식: 1K glTF(`.gltf` + `.bin` + `textures/`). 상대 경로 참조가 유지되므로 폴더째 사용하세요. 단위는 미터이고 +Y가 위입니다.
- 확인: Three.js 0.187 `GLTFLoader`로 headless Chromium(WebGL)에서 20개 모두 오류 없이 로딩·렌더링했습니다.
- 목록·치수·미리보기·저작자는 `catalog.json`에 기계가 읽을 수 있는 형태로 있습니다.

## 가구 모델 (`models/<id>/<id>_1k.gltf`)

| 미리보기 | 이름(id) | 종류 | 크기 W×H×D (m) | 저작자 | 출처 |
| --- | --- | --- | --- | --- | --- |
| ![GothicBed_01](previews/GothicBed_01.png) | Gothic Bed 01 (`GothicBed_01`) | bed | 1.494×1.534×2.04 | Kirill Sannikov | [GothicBed_01](https://polyhaven.com/a/GothicBed_01) |
| ![desk_lamp_arm_01](previews/desk_lamp_arm_01.png) | Desk Lamp Arm 01 (`desk_lamp_arm_01`) | lighting | 0.202×0.893×0.614 | Kuutti Siitonen, Yann Kervran | [desk_lamp_arm_01](https://polyhaven.com/a/desk_lamp_arm_01) |
| ![metal_office_desk](previews/metal_office_desk.png) | Metal Office Desk (`metal_office_desk`) | table | 2×0.788×0.947 | Ulan Cabanilla | [metal_office_desk](https://polyhaven.com/a/metal_office_desk) |
| ![mid_century_lounge_chair](previews/mid_century_lounge_chair.png) | Mid Century Lounge Chair (`mid_century_lounge_chair`) | seating | 1.009×1.169×1.19 | Kuutti Siitonen | [mid_century_lounge_chair](https://polyhaven.com/a/mid_century_lounge_chair) |
| ![modern_arm_chair_01](previews/modern_arm_chair_01.png) | Modern Arm Chair 01 (`modern_arm_chair_01`) | seating | 0.82×1.023×0.987 | Vibrant Nordic | [modern_arm_chair_01](https://polyhaven.com/a/modern_arm_chair_01) |
| ![modern_ceiling_lamp_01](previews/modern_ceiling_lamp_01.png) | Modern Ceiling Lamp 01 (`modern_ceiling_lamp_01`) | lighting | 0.432×0.952×0.432 | James Ray Cock | [modern_ceiling_lamp_01](https://polyhaven.com/a/modern_ceiling_lamp_01) |
| ![painted_wooden_cabinet](previews/painted_wooden_cabinet.png) | Painted Wooden Cabinet (`painted_wooden_cabinet`) | storage | 1.195×1.182×0.617 | Kirill Sannikov | [painted_wooden_cabinet](https://polyhaven.com/a/painted_wooden_cabinet) |
| ![sofa_02](previews/sofa_02.png) | Sofa 02 (`sofa_02`) | seating | 1.807×0.709×0.818 | Kirill Sannikov | [sofa_02](https://polyhaven.com/a/sofa_02) |
| ![sofa_03](previews/sofa_03.png) | Sofa 03 (`sofa_03`) | seating | 2.731×1.118×0.925 | Fran Calvente | [sofa_03](https://polyhaven.com/a/sofa_03) |
| ![wicker_basket_01](previews/wicker_basket_01.png) | Wicker Basket 01 (`wicker_basket_01`) | decor | 0.383×0.117×0.295 | Kuutti Siitonen | [wicker_basket_01](https://polyhaven.com/a/wicker_basket_01) |
| ![wooden_display_shelves_01](previews/wooden_display_shelves_01.png) | Wooden Display Shelves 01 (`wooden_display_shelves_01`) | storage | 0.372×1.556×1.078 | James Ray Cock | [wooden_display_shelves_01](https://polyhaven.com/a/wooden_display_shelves_01) |
| ![wooden_table_02](previews/wooden_table_02.png) | Wooden Table 02 (`wooden_table_02`) | table | 1.134×0.8×0.706 | Serhii Khromov | [wooden_table_02](https://polyhaven.com/a/wooden_table_02) |

## 바닥·벽 재질 (`materials/<id>/textures/`)

각 재질 폴더에 `*_diff_1k.jpg`(색), `*_nor_gl_1k.jpg`(법선, OpenGL), `*_arm_1k.jpg`(AO·거칠기·금속성)가 있습니다. `<id>_1k.gltf`는 재질 미리보기용 구(sphere) 메시이므로 장면에는 텍스처 맵을 사용하세요. 실제 반복 크기는 `catalog.json`의 `tileSizeMeters`입니다.

| 미리보기 | 이름(id) | 용도 | 1회 반복 크기 (m) | 저작자 | 출처 |
| --- | --- | --- | --- | --- | --- |
| ![diagonal_parquet](previews/diagonal_parquet.png) | Diagonal Parquet (`diagonal_parquet`) | floor | 2.36×2.36 | Jenelle van Heerden, Sergej Majboroda | [diagonal_parquet](https://polyhaven.com/a/diagonal_parquet) |
| ![floor_tiles_06](previews/floor_tiles_06.png) | Floor Tiles 06 (`floor_tiles_06`) | floor | 3.0×3.0 | Rob Tuytel | [floor_tiles_06](https://polyhaven.com/a/floor_tiles_06) |
| ![herringbone_parquet](previews/herringbone_parquet.png) | Herringbone Parquet (`herringbone_parquet`) | floor | 3.4×3.4 | Jenelle van Heerden, Sergej Majboroda | [herringbone_parquet](https://polyhaven.com/a/herringbone_parquet) |
| ![marble_01](previews/marble_01.png) | Marble 01 (`marble_01`) | floor/wall | 1.5×1.5 | Rob Tuytel | [marble_01](https://polyhaven.com/a/marble_01) |
| ![painted_concrete_02](previews/painted_concrete_02.png) | Painted Concrete 02 (`painted_concrete_02`) | floor/wall | 4.0×4.0 | Rob Tuytel | [painted_concrete_02](https://polyhaven.com/a/painted_concrete_02) |
| ![painted_plaster_wall](previews/painted_plaster_wall.png) | Painted Plaster Wall (`painted_plaster_wall`) | wall | 2.0×2.0 | Amal Kumar | [painted_plaster_wall](https://polyhaven.com/a/painted_plaster_wall) |
| ![white_plaster_02](previews/white_plaster_02.png) | White Plaster 02 (`white_plaster_02`) | wall | 1.0×1.0 | Rob Tuytel | [white_plaster_02](https://polyhaven.com/a/white_plaster_02) |
| ![wood_floor](previews/wood_floor.png) | Wood Floor (`wood_floor`) | floor | 1.7×1.7 | Dimitrios Savva | [wood_floor](https://polyhaven.com/a/wood_floor) |

