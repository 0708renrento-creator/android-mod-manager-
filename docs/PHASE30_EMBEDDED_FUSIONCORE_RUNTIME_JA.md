# Phase 30 — FusionCoreランタイムのアプリ内ビルド統合

## この段階で行うこと

- FusionCore upstreamを固定コミットのGit submoduleとして取り込み、ビルド元を追跡可能にする。
- FusionCoreのAndroid Java/Kotlin、UI resources、ARM64 native library、CoreCLR/BepInEx runtime assetsをAndroid Library moduleとしてビルドする。
- 公開SelectorActivityを経由しないよう、アプリ内の非公開BootstrapActivityとstub Activityだけを統合する。
- ゲーム起動処理とActivity hookを `:fusion_runtime` の分離プロセスに置く。
- FusionCoreのGameRuntimeをホストアプリIDに依存しないよう修正し、実際のホストパッケージ名をゲームApplication contextから取得する。
- ゲームActivityがすべて終了した後、分離ランタイムプロセスを終了して、次回起動時にNative/IL2CPPの古い状態を持ち越さないようにする。
- CIでARM64 CMake/NDKビルド、JVM unit tests、debug APK assemblyを確認する。

## ピン留めした上流ソース

Repository: https://github.com/All-Of-Us-Mods/FusionCore

Pinned revision: `37cd79c057a3807d885f9010a7ec1d9a54f2c2fa`

Upstream FusionCoreはGPL-3.0です。統合APKを配布する場合、ライセンス表示と対応するソースコード提供などの条件を満たしてください。詳細は `docs/THIRD_PARTY_LICENSES.md` を参照してください。

## この段階では未確認

- Android実機でのBootstrapActivity起動。
- 端末のMANAGE_EXTERNAL_STORAGE許可とFusionCoreの共有データ配置。
- Among Usの実プロセス開始、IL2CPPフック、CoreCLR初期化。
- BepInEx Chainloader完了、AUMOD配置、個別MODロード。
- ゲーム内のMOD機能と、Starlightを介さない実際のプレイ。

CI成功はビルド成立のみを意味し、これらの実機条件を代替しません。
