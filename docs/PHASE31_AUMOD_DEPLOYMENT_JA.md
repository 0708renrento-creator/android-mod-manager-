# Phase 31 — AUMOD payload deployment

## 目的

Phase 26–27で定義・検証したAUMODを、Phase 30でアプリ内に組み込んだFusionCore/BepInExランタイムのプラグイン領域へ配置できるようにする。

## 導入前確認

- 取り込んだ元ファイルのサイズとSHA-256を確認する。
- AUMOD v1のmanifestと全payloadを再検証する。
- Android / Among Us package / runtime API / ARM64 ABI / game versionを確認する。端末の `Build.SUPPORTED_ABIS` とAUMODマニフェストの両方に `arm64-v8a` がなければ、事前診断・実導入の両方で停止する。
- entryAssemblyがmanaged PE/CLR DLLであることを検証する。
- 解析時に記録したMOD ID、名前、版、対象ゲーム版、ローダーと、導入直前に再検証したmanifestを照合する。
- 既存MODとのID、依存関係、競合、DLL名の静的チェックを再実行する。

## 配置処理

1. AUMODアーカイブをアプリのcache workspaceに安全にstageする。
2. staged payloadの相対パス集合がmanifestのfiles一覧と完全一致することを確認する。
3. staged managed DLL集合がentrypoint / managed-library roleの一覧と一致することを確認する。
4. `FusionCore/com.innersloth.spacemafia/BepInEx/plugins/mod-<full-archive-sha256>/` に相対パスを維持して配置する。パッケージ識別子には短い8桁のハッシュではなく、アーカイブ全体のSHA-256を使う。
5. 各コピー先ファイルのSHA-256を再確認する。
6. アプリが新規作成したファイルだけを所有権レジストリへ記録する。
7. 途中失敗時は今回新規作成したファイルと空フォルダーを逆順で削除する。既存ファイルは上書きしない。
8. AUMODの `entrypoint` / `managed-library` DLL名を共存性スナップショットに保存し、既存MODとの同名DLL警告に利用する。

## 保護対象

Room schema、既存プロファイル、バックアップ形式、Starlight連携、既存FusionCore ZIP/DLLの導入・削除形式は変更しない。旧Phase版は別アプリIDで残す。Phase 31のdebug application IDは `jp.androidmodmanager.phase31`。

## まだ未確認のこと

- AUMODのentryAssemblyがBepInEx Unity IL2CPPのBasePluginを継承しているか。
- FusionCore/BepInEx Chainloaderが該当DLLを発見し、ロードを完了するか。
- runtime API 1.0の独立したhandshake / loader contract。
- IL2CPP binding、HarmonyX、MonoModおよび対象Among Us版との互換性。
- 実機でのAmong Us起動、MOD機能の動作、Starlightなしでのプレイ。

AUMODの導入成功はファイル配置・ハッシュ検証の成功を意味するだけで、ゲーム内MODロード成功を意味しない。実機ログとゲーム内テストが必要。
