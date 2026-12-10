# Handy Slicer

Bambu Lab プリンター向けの Android 用スライサー（開発中）。
スマホで STL を読み込み、プレート上に配置・編集し、スライスして LAN 経由でプリンターに送ることを目指しています。

> 非公式アプリです。Bambu Lab とは関係ありません。

## 現在できること（v0.1.0 プロトタイプ）
- STL（バイナリ / ASCII）の読み込み（複数同時選択、ファイルアプリの「開く」「共有」からも可）
- プレート上への自動配置（重ならない空き場所へ）、自動整列
- ドラッグでの移動、数値での移動・回転（X / Y / Z）・拡大縮小（% / mm、縦横比固定）
- 面で置く（タップした面を下にして接地）、回転・拡大縮小後の自動接地
- 複製・削除・全削除・中央へ・部品一覧、元に戻す / やり直し
- プリンター切り替え（A1 mini / A1 / P1S / X1 Carbon / H2D の造形範囲）、造形範囲外の警告
- 視点の回転・拡大・移動、視点プリセット（斜め / 上 / 前 / 左 / 右）

スライス・プリンター送信は今後の予定です（[docs/planning/PLAN.md](docs/planning/PLAN.md)）。

## 構成
モジュールの分け方と依存のルールは [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) を参照。

## ビルド方法（Windows）
必要なもの: Android Studio（同梱の JDK を使用）、Android SDK Platform 37、Build-Tools 36.0.0

```powershell
. .\tools\env.ps1          # この PowerShell だけに環境変数を設定（Gradle のキャッシュを D:\dev に置く）
.\gradlew.bat test          # core モジュールの単体テスト
.\gradlew.bat assembleDebug # APK: app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat installDebug  # 接続中の端末にインストール
```

サブモジュール（Bambu Studio フォーク）も含めて取得する場合:
```powershell
git clone --recurse-submodules https://github.com/KeigoTakishima/Handy-Slicer.git
```

## ライセンス
GNU Affero General Public License v3.0（[LICENSE](LICENSE)）。
`native/bambustudio` は [Bambu Studio](https://github.com/bambulab/BambuStudio)（AGPL-3.0、PrusaSlicer / Slic3r 由来）のフォークです。
