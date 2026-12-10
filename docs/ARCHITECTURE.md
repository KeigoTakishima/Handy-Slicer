# Handy Slicer — モジュール構成

目的: **機能どうしが干渉しない**こと、**作り直し（作り壊し）を減らす**こと。

---

## 1. ディレクトリ構成

```
Handy-Slicer/
├── app/                    アプリ本体（起動・画面遷移・外部からのファイル受け取り）
├── core/                   ← Android に依存しない純粋な Kotlin。PC 上で高速にテストできる
│   ├── math/               ベクトル・行列・クォータニオン・境界箱・レイ
│   ├── model/              メッシュ・部品・プレート・プリンター定義（不変データ）
│   ├── meshio/             ファイル読み込み（STL。将来 3MF / OBJ）
│   └── arrange/            配置処理（ベッドに落とす・自動整列・面で置く・はみ出し判定）
├── render/                 3D 表示（OpenGL ES 3.0）・カメラ・タッチでの選択
├── feature/                ← 画面単位の機能。feature どうしは依存しない
│   ├── editor/             プレート編集画面（今回のプロトタイプ）
│   ├── slice/      (予定)  スライス設定・実行・プレビュー
│   └── printer/    (予定)  プリンター検出（SSDP）・送信（FTPS / MQTT）
├── engine/         (予定)  libslic3r の JNI ラッパー（CMake / NDK）
├── native/bambustudio      Bambu Studio フォーク（サブモジュール、handy-slicer ブランチ）
├── docs/                   設計資料・計画資料
├── tools/                  開発用スクリプト（環境変数の設定など）
└── gradle/libs.versions.toml   依存ライブラリのバージョンを一か所で管理
```

## 2. 依存のルール（干渉を防ぐための約束）

```
app ──► feature/* ──► render ──► core/model ──► core/math
                 └──► core/arrange ─┘
                 └──► core/meshio ──┘
engine (予定) ──► core/model
```

1. **矢印の向きにしか依存しない。** 逆向き・循環は禁止。
2. **`feature` どうしは依存しない。** editor と slice の受け渡しは `core/model` の型（`Scene`）で行い、つなぐのは `app` だけ。
3. **`core` は Android に依存しない。** 計算ロジックはすべてここに置き、JVM の単体テストで確認する。
4. **データは不変（immutable）。** 部品の移動・回転などは「新しい `Scene` を返す関数」として書く。どこかで書き換えられて別機能が壊れる、ということが起きない。元に戻す（Undo）も `Scene` を保存するだけで実現できる。
5. **ネイティブ（C++）は `engine` に閉じ込める。** Bambu Studio の更新やビルドの不具合が、UI や配置処理に波及しない。
6. **バージョンは `gradle/libs.versions.toml` だけで管理。** モジュールごとにバラバラな版を書かない。

## 3. 各モジュールの責任範囲

| モジュール | 種類 | 持つもの | 持たないもの |
|---|---|---|---|
| core/math | Kotlin/JVM | `Vec3` `Quat` `Mat4` `Aabb` `Ray` | 3D プリント固有の概念 |
| core/model | Kotlin/JVM | `Mesh` `ModelObject` `Transform` `Scene` `PrinterProfile` | 計算アルゴリズム・入出力 |
| core/meshio | Kotlin/JVM | STL の読み込み | Android の `Uri` 等（呼び出し側が `ByteArray` を渡す） |
| core/arrange | Kotlin/JVM | ベッドに落とす、自動整列、空き場所探し、面で置く、はみ出し判定 | 表示・UI |
| render | Android ライブラリ | OpenGL 描画、カメラ操作、タッチ判定（どの部品・どの面か） | 編集のルール（「移動した」を通知するだけ） |
| feature/editor | Android ライブラリ（Compose） | 編集画面、状態管理（ViewModel）、Undo/Redo | 描画の詳細・ファイル形式の詳細 |
| app | Android アプリ | 起動、インテント受信、テーマ | 業務ロジック |

## 4. 将来の追加で触る場所

| やりたいこと | 追加・変更する場所 | 影響しない場所 |
|---|---|---|
| 3MF / OBJ 読み込み | `core/meshio` | editor・render |
| 配置アルゴリズムの改良（凸包ベースなど） | `core/arrange` | 他すべて |
| スライス | `engine` と `feature/slice` を新設 | editor・render |
| プリンター送信 | `feature/printer` を新設 | editor・slice |
| 対応プリンターの追加 | `core/model` の `PrinterProfile` | 他すべて |

## 5. 座標系
- Bambu Studio と同じく **Z が上**、プレートの**手前左の角が原点**、単位は mm。
- メッシュは読み込み時に中心を原点へ移動し、部品の位置は `Transform.position`（部品中心の X / Y と、底面がベッドに付くように調整した Z）で持つ。
