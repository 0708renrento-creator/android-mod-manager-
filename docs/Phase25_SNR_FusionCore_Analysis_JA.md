# Phase 25 — SNR / FusionCore 直接起動の互換性調査

調査基準日: 2027-01-02

## 調査した上流ソース

- SuperNewRoles: `SuperNewRoles/SuperNewRoles`
  - 最新リリース: `3.3.1.0`
  - 公開日時: 2027-01-01 06:00:31 UTC
  - 対象コミット: `d0257638082b8aaa0d91c5efa34c45ae60f111ea`
  - リンク: https://github.com/SuperNewRoles/SuperNewRoles/releases/tag/3.3.1.0
- FusionCore: `All-Of-Us-Mods/FusionCore`
  - 調査コミット: `37cd79c057a3807d885f9010a7ec1d9a54f2c2fa`
  - リンク: https://github.com/All-Of-Us-Mods/FusionCore
- BepInEx Fusion: `All-Of-Us-Mods/BepInExFusion`
  - リンク: https://github.com/All-Of-Us-Mods/BepInExFusion

## SNR側で確認できたこと

`SuperNewRoles/SuperNewRoles.csproj` は `net6.0` を対象にしており、最新版の製品バージョンは `3.3.1.0` です。プラグイン本体は `BepInEx.Unity.IL2CPP.BasePlugin` を継承し、HarmonyX / Il2CppInterop APIを使用します。

Android向け処理は現行ソースに残っています。メインロード処理にはAndroid時の同期パッチ適用経路があり、AssetManagerはAndroid用の `_android.bundle` リソースを選択します。PatcherUpdaterにはAndroid用の別リストがありますが、現行ソースでは空です。

`SuperNewRoles.Tests/AssemblySafetyTests.cs` は、プラグインDLL内にP/Invoke属性付きメソッドが存在しないことをテストしています。今回のアプリは実際のDLLのMethodDef属性からP/Invoke数を読みます。0件ならこの一つのテスト条件に一致する証拠ですが、Starlightの全安全性検査やFusionCoreとの互換性を保証するものではありません。

ビルド時のゲーム参照は、Debugでは `$(AmongUs)/BepInEx/core` と `interop`、Releaseでは `$(Build)/core` と `interop` から読み込みます。したがって、単にPC用DLLをAndroidへコピーするだけではなく、実際に使うAmong Us / IL2CPP / BepInEx参照一式に合わせてビルドする必要があります。

## FusionCore側で確認できたこと

FusionCoreのREADMEはCoreCLR実行環境を.NET 10.0と説明し、標準BepInExではなく独自のBepInEx Fusionを使用すると記載しています。FusionCoreのネイティブ起動コードは、`BepInEx.Unity.IL2CPP` アセンブリにある `BepInEx.Unity.IL2CPP.FusionCoreEntrypoint.Start` を呼び出します。

BepInEx FusionのBepInEx.Coreプロジェクトは `net35;netstandard2.0` をターゲットにし、HarmonyX 2.10.2、MonoMod.RuntimeDetour 25.4.0-alpha.dev、MonoMod.Utils 25.0.15-alpha.devを参照しています。これは、FusionCoreが実行するCoreCLRのターゲットと、個別のBepInExクラスライブラリのターゲットが異なることを意味します。

## Phase 25でアプリに追加した検査

アプリはFusionCoreの `BepInEx/core`、`interop`、`plugins` を読み取り専用で検査し、SNR DLLをファイル名またはAssembly名で検出します。SNRが検出された場合は次の情報をまとめて表示します。

- AssemblyのTargetFrameworkMoniker
- P/Invoke属性付きメソッド数（DLLを実行せずMethodDefフラグから確認）
- BepInEx.Unity.IL2CPP、BepInEx.Core、0Harmony、Il2CppInterop.Runtimeの検出状況
- SNR DLLに紐づくAssembly依存関係の確認候補
- SNRが参照する型・メソッド・フィールドの署名照合候補
- 読み取り不能・安全上限により完全確認できなかった項目

P/Invoke数0件、必要なローダーDLLの検出、依存参照とAPI署名に確認候補なし、走査完全性などが満たされた場合だけ「静的照合を通過」と表示します。これはインストールを自動ブロックする判定ではなく、起動テストに進むための静的な材料です。

## 現時点の結論

**SNRのAndroid向けソースは存在しますが、SNR v3.3.1.0がFusionCoreでそのまま起動できることは、上流ソースだけでは確認できません。**

.NET 6.0向けアセンブリという情報だけで.NET 10.0上の起動不可とは断定できません。一方、FusionCoreは独自のBepInEx Fusionと異なるMonoMod構成を使うため、実際のSNR DLLのAssemblyRef・型・メソッド署名と、端末上のFusionCore core / interop DLLを照合する必要があります。

Phase 25はこの照合をアプリ内で行えるようにしました。現行のSNRリリースDLLを実際のFusionCore端末へ入れた結果ではないため、今の段階では「起動可能」や「Starlightなしで動作確認済み」とは表示しません。最終確認には、同じ端末・Among UsバージョンでのFusionCore起動、BepInExログのChainloader完了、SNRロード結果、ゲーム内機能テストが必要です。
