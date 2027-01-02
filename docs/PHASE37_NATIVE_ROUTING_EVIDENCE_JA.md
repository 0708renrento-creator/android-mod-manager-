# Phase 37 — Native Library routingの診断

## 変更

FusionCoreの固定リビジョンに含まれる `NativeLibraryManager` と同じライブラリ振り分け、symlink作成、Bootstrap ClassLoaderのnativeLibraryPathElements先頭挿入の処理を維持したまま、呼び出し前後にイベントを記録する。

- `FUSION_NATIVE_ROUTING_INSTALLING`：FusionCoreのNative Library検索経路を設定開始。
- `FUSION_NATIVE_ROUTING_READY`：symlinkとnative search pathの設定処理が完了。
- `FUSION_NATIVE_ROUTING_FAILED`：例外クラスと短いエラー内容を記録し、元の例外を再throwする。

起動診断は、具体的なNative Library routing失敗を一般的なBootstrap errorより優先する。これにより、native-overridesフォルダー作成、symlink差し替え、Android内部ClassLoaderへの反映で停止した場合を分けられる。

## 変更しないもの

FusionCoreのライブラリ選択規則、パス優先順位、symlink対象、NativeLibraryPathElementsの挿入順序、BepInEx/CoreCLR/IL2CPPの実行ロジックは変更しない。新しいランタイムやローダーを追加する段階ではない。

## 判定の限界

`FUSION_NATIVE_ROUTING_READY` はパス設定処理が正常終了したことだけを示す。個々の `.so` が端末上でロードされたこと、CoreCLRの初期化、IL2CPPのGameAssembly解決、Unity画面表示、Chainloaderの完了、AUMODのロードやゲーム内動作は証明しない。これらは実機で順番に確認する必要がある。
