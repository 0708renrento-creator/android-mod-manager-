# Phase 39 — 内蔵FusionCoreランタイムAPK検証

## 目的

APKを組み立てられたことと、ゲーム起動に必要なFusionCoreランタイム一式がAPKへ正しく格納されたことを分けて確認する。必要なファイルが欠けたAPKは成果物としてアップロードしない。

## 検証対象

- 必須アセット `assets/BepInEx-arm64.zip` と `assets/dotnet-arm64.zip` のSHA-256。
- BepInExアーカイブ内の `BepInEx.Core.dll`、`BepInEx.Unity.IL2CPP.dll)、`0Harmony.dll`。
- .NETアーカイブ内の `System.Private.CoreLib.dll` と `Microsoft.NETCore.App.runtimeconfig.json`。
- 内部ZIPのCRC、重複エントリー、異常パス、エントリー数上限。
- ARM64用ネイティブライブラリ13個（FusionCore、CoreCLR、Dobby、.NET Native依存ライブラリなど）。
- 任意の `il2cpp2mono-arm64.zip` は存在する場合のみSHA-256とZIP整合性を検証する。

アーカイブはメモリへ一括展開せず、一時ファイルへストリーミングして検査する。検査はファイル名、ハッシュ、ZIP構造のみを読み、DLLや.soを実行しない。

## CIの順番

1. JVM単体テスト。
2. ARM64を含むDebug APKビルド。
3. 完成APKに対するFusionCoreランタイム検査。
4. すべて成功した場合のみActions Artifactへアップロード。

検証スクリプト：`scripts/verify_embedded_runtime_apk.py`

SHA-256の固定値は現在の `third_party/FusionCore` submodule revisionに対応する。FusionCoreを更新する場合は、意図した更新であることを確認し、アセットのハッシュと必須ファイル一覧を同時に見直す。

## 変更しないもの

- Roomデータベース、既存ファイル、プロファイル、バックアップ形式。
- FusionCoreの起動経路、AUMODの導入・削除、既存MOD配置。
- Starlight連携や通常版Among Usの起動機能。

## 検証の限界

この検査はAPKの同梱物が揃っていることを保証するビルド時チェックであり、Android実機でのBootstrap起動、ストレージ権限、Unity/IL2CPP初期化、BepInEx Chainloader、個々のMODロード、ゲーム内動作を保証しない。実機検証は引き続き必要。
