# Phase 29.1 — FusionCore SAFスキャン修正

## 見つかった不具合

Phase 29時点の `listChildrenBounded` は、Storage Access Framework（SAF）の子ドキュメントURIに `DocumentFile.fromTreeUri()` を使用していました。`fromTreeUri` は選択済みツリーのルートDocumentFileを返すため、列挙した子ファイル／子フォルダーを正しく表せず、ルートを繰り返し走査してDLLを見落とす可能性がありました。

## 修正

- SAFの子一覧から document ID、表示名、MIME type、サイズを読み取り、軽量な `FusionCoreScanDocument` として保持します。
- 子ファイルを開くときは元のtree URIと、その子自身のdocument IDからdocument URIを構築します。
- 子フォルダーを再帰するときも、親のdocument IDではなく列挙した子のdocument IDを次の検索に使います。
- MIME typeが不明でも子のdocument IDを失わず、読み取り上限・サイズ不明の可能性を診断に残します。
- 既存の最大8,000ノード、16階層、DLL数・読込バイト数の上限は維持します。

## 回帰テスト

- フォルダーMIME typeの判定
- 子DLLのdocument IDとファイル名の保持
- MIME typeが不明な子ドキュメントの識別

## 影響範囲

修正対象はFusionCoreの読み取り専用Assembly / API互換性スキャンです。ファイルの導入・削除、AUMOD検証、プロファイル、バックアップ、Roomデータ形式には変更を加えません。

この修正はスキャン結果の正確性を改善するもので、ゲーム起動・BepInEx初期化・MODロードの成功を意味しません。
