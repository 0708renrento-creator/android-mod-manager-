# Phase 35 — Chainloaderで生成できるAUMOD entrypointの確認

## 目的

Phase 34の検査では、BepInEx IL2CPPの属性・継承関係まで確認できるようにした。Phase 35では、Chainloaderが実際にプラグインを生成できる条件も確認する。

## 追加条件

AUMOD v1のentryAssemblyは、次の条件をすべて満たす型を少なくとも1つ含む必要がある。

- `BepInEx.BepInPlugin` 属性がentryAssembly内のプラグインクラスへ直接付いている。
- publicで、abstract/interfaceではない。
- `BepInEx.Unity.IL2CPP.BasePlugin` まで継承している。継承中の中間クラスが同じAUMODのmanaged-library内にある場合はそのmetadataも解決する。
- publicな引数なしインスタンスコンストラクター `.ctor` がある。

公式IL2CPP Chainloaderのプラグイン生成は `Activator.CreateInstance(type)` を使用するため、引数なしで生成できない型は読み込み入口として通さない。

## 検査の限界

検査対象DLLを実行・ロードせず、PE/CLRのTypeDef、MethodDef、CustomAttribute、AssemblyRef情報のみを読む。これでBepInEx Chainloaderに渡す入口の形を静的に確認するが、依存DLLの実行時解決、Unity/IL2CPP APIとの互換性、プラグインのLoad処理成功、ゲーム内の機能動作を保証するものではない。

解析上限は16 managed assemblies、1 DLLあたり8MiB、合計32MiB。未対応metadataや上限超過は成功扱いにせず停止する。
