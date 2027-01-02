# Phase 28 — FusionCore起動前チェック

## ソース確認済みの前提
対象FusionCoreコミット：`37cd79c057a3807d885f9010a7ec1d9a54f2c2fa`（2026-12-26）。

- FusionCore READMEはAndroid API 24を最小値、Android 11（API 30）以降をテスト済みと説明。
- `fusionApp/build.gradle.kts` のABIフィルターは `arm64-v8a` のみ。
- `SelectorActivity` がインストール済みIL2CPPゲームを一覧表示し、ユーザーに対象ゲームを選ばせる。
- `BootstrapActivity` は `exported=false`。SelectorActivityから内部的に呼ばれ、対象ゲームのPackage Context、フック、ランタイムを準備して起動する。

## 実装した検査
1. FusionCoreとAmong Usのインストール・Launcher Activityの有無。
2. 端末ABIにarm64-v8aがあるか。
3. Among Usのbase APKとsplit APK内に `lib/arm64-v8a/libil2cpp.so` があるか。
4. Android API 24未満は停止、API 24〜29は注意。
5. FusionCoreの保存先権限未設定は注意として表示。
6. APKの読み取り失敗や検査上限到達は判定不能。

APKのZIP中央ディレクトリだけを読むため、ゲームライブラリやMODコードを抽出・実行しない。

## 起動の流れ
1. 「FusionCoreのゲーム選択画面を開く」を押す。
2. FusionCore側でAmong Usを選択する。
3. FusionCoreのBootstrap経由でゲームを起動する。
4. MODがロードされたかはFusionCoreのログで確認する。

## 未実装・未検証
- FusionCore本体のこのアプリへの統合。
- SNRの.NET 6 DLLを.NET 10用へ変換する処理。
- 実機でのランタイム起動、MODロード、ゲーム内テスト。
- 静的チェックはランタイム成功を保証しない。

## 既存データ
Roomスキーマや既存データ形式を変更しない。プロファイル、保存ファイル、GitHub設定、FusionCore管理記録を保持する。
