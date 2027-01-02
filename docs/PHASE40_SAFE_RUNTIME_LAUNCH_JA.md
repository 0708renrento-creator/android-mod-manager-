# Phase 40 — 起動前ストレージ検査と二重起動防止

## 目的

FusionCoreのBootstrapを開始する前に、実際の保存先へ書き込めることと、ゲームAssets・ランタイム展開に必要な空き容量を確保できることを確認する。既にFusionCore専用プロセスが動いている場合は、2つ目のBootstrapを開始しない。

## 起動前ストレージ検査

- Android版Among Usのbase APKとsplit APKを読み取り、FusionCoreの `copyAssets()` と同じ対象である `assets/` エントリーの未圧縮サイズを合計する。
- 同じAPK構成から計算したSHA-256 fingerprintと `FusionCore/<game package>/Assets/.fusion_copied` を比較する。一致した場合はAssetsを再コピーしない前提で見積もる。
- 共有ストレージの `FusionCore` とアプリ専用の `fusion_runtime` へ小さな一時ファイルを作成し、同期書き込み後に削除する。削除できなかった一時ファイルは再度削除を試す。
- 外部ストレージはAssetsコピー予定容量 + 128 MiB、アプリ専用ストレージはランタイムが既に存在する場合も常に256 MiBを最低空き容量として要求する。部分展開を完了済みと誤認しないため、アプリ専用領域の余裕は起動ごとに確認する。
- APK ZIPの読み取り不能、Assetsサイズ不明、書き込み不可、または空き容量不足の場合はBootstrapを開始しない。既存Assets、BepInEx、MOD、Roomデータ、バックアップは削除・上書きしない。

## 二重起動防止

- マネージャープロセス内のAtomicBooleanで同時の起動要求を直列化する。
- ActivityManagerで `<applicationId>:fusion_runtime` が動作中かを確認し、動作中なら `ALREADY_LAUNCHING` として新しい起動要求を拒否する。
- AndroidがBootstrap起動を受理した直後は8秒のクールダウンを設け、専用プロセスが一覧へ現れるまでの短い隙間を補う。
- このロックはアプリ内の起動要求だけに適用する。MODのロード順や既存のFusionCore Activity / Instrumentation処理は変更しない。

## テスト

- `FusionCoreRuntimeStoragePreflightTest`：未マウント、外部/内部書込み不可、容量不明、外部容量不足、初回内部容量不足、境界値、既存ランタイム再利用、整数オーバーフローを検証。
- `FusionCoreRuntimeProcessIdentityTest`：専用プロセス名を厳密一致で判定し、別プロセス名を誤検出しないことを検証。

## Debug APKの識別

Phase 40は `jp.androidmodmanager.phase40` / versionCode `40` / `0.40.0-phase40` でビルドする。Phase 38アプリをアンインストールせずに並行インストールできる一方、Androidのアプリ専用データはパッケージID間で自動移行されない。旧版のプロファイルや取り込み済みファイルが必要な場合は、旧版アプリでバックアップを作成し、新版で復元・再取り込みする。

## 変更しないもの

- Roomスキーマ、既存DB、インポート済みファイル、プロファイル、バックアップ形式。
- `FusionCore/BepInEx/plugins` の既存MOD配置、MODのインストール/削除処理。
- FusionCoreのBootstrap、ネイティブライブラリrouting、GameClassLoader、Activity handoff本体。
- Starlight連携および通常版Among Usの起動機能。

## 検証の限界

この段階は起動前の保存先と容量の検査、および同一アプリ内の二重起動防止である。実機での書き込み権限、端末固有のストレージプロバイダー、Androidが返す実行中プロセス一覧、Bootstrap起動、Unity/IL2CPP初期化、BepInEx Chainloader、MODのゲーム内動作は、端末上で別途確認する必要がある。空き容量の最低値は安全余裕であり、ゲームAssets以外のすべての一時使用量を厳密に予測するものではない。
