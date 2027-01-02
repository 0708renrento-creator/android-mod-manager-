# Phase 33 — 内蔵FusionCoreからゲームActivityへの実際の受け渡し確認

## 目的

「起動ボタンを押せた」ことと「FusionCoreのBootstrapが動いた」ことと「Among UsのゲームActivityが再開した」ことを別々に扱う。診断のために、管理アプリと `:fusion_runtime` プロセスの間で共有するアプリ内イベント記録を追加する。

## イベント記録の仕組み

新しい起動ごとにUUIDのセッションIDを作成する。管理アプリ側で `LAUNCH_REQUESTED` を記録してから、同じIDをBootstrap ActivityのIntent extraへ渡す。Bootstrapプロセス側の `FusionCoreRuntimeApplication` がそのIDを受け取り、Bootstrap Activityの生成・ResumeやFallback Stubの生成を記録する。

ゲームActivityは、FusionCoreの `GameRuntime.GameInstrumentation` が `newActivity` とActivity lifecycleを仲介する。FusionCoreはゲームActivityの `mApplication` をゲーム側Applicationへ差し替えるため、管理アプリApplicationの通常の `ActivityLifecycleCallbacks` だけではゲームActivityのイベントを観測できない。そこで、Instrumentation override内でActivityのインスタンス化、準備、Create、Resume、Destroyを記録する。

イベントはアプリ内files領域のTSVファイルへ追記し、プロセス間ファイルロックを使う。記録する内容はtimestamp、PID、セッションID、イベント名、Activityクラス名だけで、ゲームチャットや個人データは記録しない。起動開始時に前回の診断ログだけを初期化する。診断読み取りは最大64KiBに制限する。

## 診断段階

- LAUNCH_REQUESTED：管理アプリが内蔵起動を要求した。
- BOOTSTRAP_START_ACCEPTED：AndroidのstartActivity要求が例外なく戻った。
- BOOTSTRAP_ACTIVITY_CREATED / RESUMED：内蔵Bootstrap Activityが生成・再開した。
- FALLBACK_STUB_CREATED：ゲームActivityへの動的受け渡しに失敗し、Stub側へ到達した。
- GAME_ACTIVITY_INSTANTIATED / PREPARED / CREATED / RESUMED：FusionCoreのInstrumentationがゲームActivityを生成・準備し、実際にResumeまで進めた。
- BepInEx LogOutput.logの更新時刻とChainloader initialized / startup complete：ゲーム側Activity起動とは独立して、ローダーの初期化記録を確認する。

診断は、起動失敗、Bootstrap未到達、Stub到達、ゲームActivity未Resume、ゲームActivity Resume、BepInExログ未更新、Chainloader未完了、Chainloader完了を別の状態として表示する。

## テスト

イベント行の不正形式・別セッションの混在、事前条件失敗、Bootstrap未到達、Fallback Stub、ゲームActivityがResumeしない場合、Resume後の古いBepInExログ、Chainloader未完了、Chainloader完了を単体テストする。

## まだ実機で確認する必要があること

ゲームActivityのResumeは、Unityが正常に初期化して描画したことを意味しない。Chainloader完了も特定MODのロード・動作を保証しない。実機でUnity画面、CoreCLR、IL2CPP、BepInEx、対象MOD DLL、ゲーム内機能を順に確認する必要がある。問題発生時はイベントジャーナル、BepInEx LogOutput.log、FusionCoreのクラッシュログを合わせて原因を切り分ける。
