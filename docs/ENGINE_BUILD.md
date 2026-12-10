# スライスエンジン（libslic3r）の Android ビルド方針

## 方針
- Bambu Studio フォーク（`native/bambustudio`、ブランチ `handy-slicer`）の `src/libslic3r` を
  Android NDK（clang）で **静的ライブラリ**としてビルドし、`engine` モジュールの JNI 共有ライブラリ
  `libhandyslicer.so` にリンクする。
- 対象 ABI は `arm64-v8a`（実機 Edge 50 Pro）を最優先。エミュレーター用 `x86_64` は後から追加。
- ホストは Windows。NDK の CMake toolchain ＋ SDK 同梱の CMake 4.1.2 / Ninja を使う（WSL・MSYS 不要）。
- 依存ライブラリのソース・ビルド結果はリポジトリ外の `D:\dev\handy-deps`（`HS_DEPS_ROOT`）に置く。

## 依存ライブラリ
| ライブラリ | 版 | 扱い |
|---|---|---|
| Boost | 1.84.0（CMake 版） | ビルド。Locale は ICU なし（iconv は API 28+ の bionic を使用） |
| oneTBB | 2021.5.0 | ビルド（静的） |
| CGAL | 5.4 | ヘッダーのみ。GMP/MPFR は使わず Boost.Multiprecision で代用（`CGAL_DISABLE_GMP`） |
| NLopt | 2.5.0 | ビルド |
| expat | フォーク同梱 | ビルド |
| libpng | 1.6.35 | ビルド |
| zlib | NDK 同梱 | そのまま |
| cereal | 1.3.0 | ヘッダーのみ |
| libnoise | 1.0.0（bambulab） | ビルド |
| Eigen, Clipper, Clipper2, admesh, libigl, qhull, miniz など | フォーク同梱 | libslic3r と一緒にビルド |

### モバイル版では外すもの（`SLIC3R_MOBILE=ON`）
| 依存 | 使っている機能 | 外す理由 |
|---|---|---|
| OpenCASCADE | STEP 読み込み、文字の立体化 | 巨大。当面 STL/3MF のみ |
| assimp | OBJ 以外の各種形式の読み込み | 当面不要 |
| OpenCV | テクスチャからの色変換 | 当面不要 |
| OpenVDB | SLA の中空化、一部のツリーサポート | FDM の通常スライスには不要（任意依存） |
| GMP / MPFR / OpenMeshCraft | 高精度メッシュブーリアン | MCUT で代用（`SLIC3R_ALLOW_MCUT_BOOLEAN`） |
| Freetype / fontconfig | 文字の立体化 | 当面不要 |

フォーク側の変更は `SLIC3R_MOBILE` の条件付きにして、upstream への追従時の衝突を最小にする。

## ビルド手順
```powershell
. .\tools\env.ps1
.\tools\native\build-deps.ps1 -Abi arm64-v8a      # 依存ライブラリ（初回のみ、数十分）
.\gradlew.bat :engine:assembleDebug              # libslic3r + JNI（予定）
```
