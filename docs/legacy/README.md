# 旧 NovaCraft Renderer の資料

**ここにあるものは現行のプロジェクトを説明していない。**

対象は Forge 1.20.1 向けの軽量化・シェーダー統合 MOD で、チャンク描画最適化、LOD、
CTM、独自のシェーダーパイプラインを持っていた。そのコードは 2026-08-10 に削除され、
コミット `dcf2a5c` に残っている。

現行の NovaCraftShader は NeoForge 1.21.1 向けの Vulkan / MoltenVK API MOD で、
Minecraft の描画には手を触れず、他の MOD へ Compute を提供する。**目的も構造も別物。**

| ファイル | 内容 |
|---|---|
| [`SPECIFICATION.md`](SPECIFICATION.md) | 旧 MOD の仕様書 |
| [`CHECKLIST.md`](CHECKLIST.md) | 旧 MOD の Phase 別チェックリスト |
| [`TODO.md`](TODO.md) | 旧 MOD の TODO |

削除せず残してあるのは、旧実装から移植する際にどういう意図で書かれたコードだったかを
確認できるようにするため。**保守はしておらず、記述が現行コードと矛盾していても
そちらが正しいわけではない。**

現行の情報は次を参照。

- [`../../README.md`](../../README.md) — 到達点、ビルド、テスト
- [`../../INVENTORY.md`](../../INVENTORY.md) — 旧 Vulkan 実装の評価と、何を移植し何を捨てたか
- [`../compute-api.md`](../compute-api.md) — 他の MOD 向け Compute API の手引き
