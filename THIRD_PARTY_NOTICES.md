# Third-party notices

このプロジェクトは、次のオープンソースのライブラリを利用しています。
バージョンは `gradle/libs.versions.toml` を参照してください。各ライブラリは、それぞれのライセンスに従って利用しています。

## ライブラリ（実際にビルドに含まれるもの）

| ライブラリ | ライセンス | 配布元 |
| --- | --- | --- |
| AndroidX（Core KTX / Activity Compose / Lifecycle） | Apache License 2.0 | https://developer.android.com/jetpack/androidx |
| Jetpack Compose（BOM / UI / Graphics / Material 3 / Material Icons Core・Extended） | Apache License 2.0 | https://developer.android.com/jetpack/compose |
| Coil（coil-compose） | Apache License 2.0 | https://github.com/coil-kt/coil |
| Kotlin Coroutines（core / android） | Apache License 2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| Kotlin 標準ライブラリ | Apache License 2.0 | https://github.com/JetBrains/kotlin |

Apache License 2.0 の全文：https://www.apache.org/licenses/LICENSE-2.0

アプリの配布物（APK / AAB）にこれらを含める場合、Apache License 2.0 の条件（ライセンス文の同梱など）に従ってください。
アプリ内に「オープンソースライセンス」の画面を設ける場合は、上記の表の内容を表示すれば足ります。

## ビルド用ツール

Android Gradle Plugin、KSP、Secrets Gradle Plugin、Google Services Plugin などのビルドツールは、成果物には含まれません。

## 素材（画像など）

リポジトリに含まれる画像は、**ソースコードの MIT License の対象外**です。公開前に、次の点を確認し、必要なら下の表を書き換えてください。

| ファイル | 内容 | 権利・出典 |
| --- | --- | --- |
| `app/src/main/res/drawable/ic_ink_motion_final.png`、`app/src/main/res/mipmap-*/ic_launcher*.png` | アプリアイコン | Google AI（画像生成）で作成・トリミング調整 |
| `docs/banner.jpg`、`docs/foldable_ui.jpg` | README 用ビジュアル画像（APK には含まれません） | Google AI（画像生成・C2PA メタデータあり）で作成 |
| `app/src/main/res/drawable/bg_night_city.jpg` | 内蔵の背景画像（夜景ボケ） | Google AI（画像生成・SynthID / C2PA メタデータあり）で作成 |
| `app/src/main/res/drawable/bg_sunset_ocean.jpg` | 内蔵の背景画像（夕暮れビーチ） | Google AI（画像生成・SynthID / C2PA メタデータあり）で作成 |

AI で生成した画像を使う場合は、利用したサービスの規約（公開・再配布・商用利用の条件）を確認してください。
