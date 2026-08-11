# NovaCraft Renderer - チェックリスト

> **これは旧 NovaCraft Renderer の資料であり、現行のものではない。**
>
> Forge 1.20.1 向けの軽量化・シェーダー統合 MOD（LOD、CTM、独自シェーダーパイプライン）
> について書かれている。そのコードは 2026-08-10 に削除され、`dcf2a5c` に残っている。
>
> 現行の NovaCraftShader は NeoForge 1.21.1 向けの Vulkan / MoltenVK API MOD で、
> 目的も構造も別物。現行の情報は [`../../README.md`](../../README.md) と
> [`../../INVENTORY.md`](../../INVENTORY.md) を参照。
>
> 移植の参考として残してあるだけで、保守はしていない。

---


> 各 Phase の品質保証・完了確認用
> ターゲット: Forge 1.20.1 (47.x) / 将来: NeoForge, Fabric
> 最終更新: 2026-02-10

---

## Phase 1 完了チェック: 基盤 & レンダリングエンジン

### Forge 1.20.1 ビルド・基盤

- [ ] `./gradlew build` が成功する (ForgeGradle 6.x)
- [ ] Minecraft 1.20.1 + Forge 47.x で起動確認済み
- [ ] mods.toml が正しい (kotlinforforge, Forge/MC バージョン制約)
- [ ] Kotlin for Forge 4.x が動作する
- [ ] @Mod エントリポイントが呼ばれる
- [ ] FMLCommonSetupEvent / FMLClientSetupEvent / FMLDedicatedServerSetupEvent が発火する
- [ ] ForgeConfigSpec でクライアント/サーバー設定が保存・復元される
- [ ] Mixin が正しく適用される (共通 + クライアント専用)
- [ ] 既存のメニュー・設定画面がそのまま動作する
- [ ] 既存ウィジェットが再利用されている

### core/ と forge/ の分離

- [ ] core/ から forge/ パッケージを import していない
- [ ] client/ から forge/ パッケージを import していない
- [ ] server/ から forge/ パッケージを import していない
- [ ] Forge 固有 API (@Mod, @SubscribeEvent, SimpleChannel, ForgeConfigSpec) は全て forge/ 内
- [ ] mixin/ に Forge API の import がない

### レンダリングバックエンド

- [ ] BackendSelector が OS/GPU/ドライバを正しく検出する
- [ ] GL33Backend がフォールバックとして動作する
- [ ] GL41Backend が macOS で正しく選択される
- [ ] GL43Backend が Compute Shader 対応環境で選択される
- [ ] GL45Backend が DSA 対応環境で選択される
- [ ] 各バックエンドでワールドが正常に描画される

### 地形レンダリング (Sodium/Embeddium 全機能)

- [ ] チャンクが正しく描画される (ブロック, 流体, 半透明含む)
- [ ] Greedy Meshing でポリゴン数削減
- [ ] Compact Vertex Format 適用
- [ ] マルチスレッドメッシュビルド動作 (スレッド数設定可能)
- [ ] Region ベースメモリ管理
- [ ] GL43+ で Multi-Draw Indirect 動作
- [ ] Draw Batch Cache (カメラ静止時)
- [ ] Quad 分割半透明ソート
- [ ] Chunk Face Culling, Biome Blending, Fog Occlusion
- [ ] 描画距離 24+ チャンクで安定動作

### カリング

- [ ] Frustum Culling 動作
- [ ] Occlusion Culling 動作 (グラフベース)
- [ ] Fog Occlusion 動作
- [ ] Entity/Particle/Block Entity Distance Culling 動作
- [ ] macOS Software Occlusion フォールバック動作

### エンティティ・パーティクル・即時モード

- [ ] エンティティ正常描画 + バッチ最適化
- [ ] パーティクル正常描画 + バッチ最適化
- [ ] テキストレンダリング最適化
- [ ] Sprite Animation 可視のみ更新

### メモリ

- [ ] メモリリーク検出されない (ワールド読み込み/破棄繰り返し)
- [ ] Upload Buffer メモリ使用量適正
- [ ] MemoryTracer デバッグモード動作

### その他最適化

- [ ] Cloud Rendering, Borderless Fullscreen, Chunks Fade In
- [ ] FPS Viewer 拡張, Driver Workarounds

### 設定 UI

- [ ] 一般/品質/パフォーマンス/詳細 タブ動作
- [ ] ForgeConfigSpec と同期
- [ ] リアルタイム反映, 永続化

### MOD 互換性 (Forge 1.20.1)

- [ ] Forge Rendering Hooks (RenderLevelStageEvent) 正常動作
- [ ] Forge Model System (IModelData, BakedModel) 尊重
- [ ] Embeddium ロード時に警告表示
- [ ] Oculus ロード時に警告表示
- [ ] OptiFine ロード時に警告表示
- [ ] **Create MOD と共存動作する**
- [ ] JEI と共存動作する
- [ ] Starlight と共存動作する
- [ ] FerriteCore と共存動作する

### プラットフォーム

- [ ] **Windows + NVIDIA** で正常動作・最大パフォーマンス
- [ ] **Windows + AMD** で正常動作
- [ ] **Windows + Intel iGPU** で正常動作・フォールバック
- [ ] **Linux + NVIDIA (proprietary)** で正常動作
- [ ] **Linux + AMD (Mesa/RADV)** で正常動作
- [ ] **Linux + Intel (Mesa)** で正常動作
- [ ] **macOS Apple Silicon M1** で GL 4.1 バックエンド動作
- [ ] **macOS Apple Silicon M2/M3** で GL 4.1 バックエンド動作
- [ ] 全プラットフォームでバニラ比 FPS 2x+ 向上

---

## Phase 2 完了チェック: シェーダー & テクスチャ

### シェーダーパイプライン

- [ ] Shadow / GBuffer / Deferred / Composite / Final パス動作
- [ ] FramebufferManager, UniformManager 正常動作

### シェーダーパック互換性

- [ ] **SEUS Renewed** 動作
- [ ] **BSL Shaders** 動作
- [ ] **Complementary Shaders** 動作
- [ ] **Sildurs Vibrant Shaders** 動作
- [ ] **Chocapic13's Shaders** 動作
- [ ] **Continuum** 動作 (LabPBR 依存)
- [ ] OptiFine フォーマットの任意パック読み込み可能
- [ ] パック固有設定 GUI 動作
- [ ] パック切替がクラッシュなし
- [ ] シェーダー OFF 時に Phase 1 パフォーマンス維持

### シェーダーコード変換

- [ ] OptiFine 構文→内部形式変換
- [ ] macOS GLSL #version 410 制約適用

### CTM

- [ ] OptiFine CTM フォーマット (.properties) 読み込み
- [ ] Continuity 拡張フォーマット読み込み
- [ ] **ctm** (47タイル), **ctm_compact**, **horizontal**, **vertical** 動作
- [ ] **h+v**, **top**, **random**, **repeat**, **fixed** 動作
- [ ] **overlay系** 全タイプ動作
- [ ] Emissive Textures 発光表示 (ブロック+アイテム)
- [ ] Custom Block Layers 動作
- [ ] ガラス板カリング Fix 動作
- [ ] CTM がシェーダーと共存動作

### PBR テクスチャ

- [ ] LabPBR / OldPBR 自動検出・適用
- [ ] Normal Map (_n), Specular Map (_s), Height Map 読み込み
- [ ] POM (Parallax Occlusion Mapping) 動作
- [ ] PBR データがシェーダーに正しく渡される

### 高解像度テクスチャ

- [ ] 32x / 64x / 128x / 256x / 512x パック動作
- [ ] テクスチャステッチングなし
- [ ] Mipmap 正常, Anisotropic Filtering 動作
- [ ] VRAM 動的管理機能

### プラットフォーム (Phase 2)

- [ ] macOS: シェーダー GLSL #version 410 制約下で動作
- [ ] macOS: CTM, PBR 動作
- [ ] Windows/Linux: シェーダー最大品質で安定動作

---

## Phase 3 完了チェック: LOD & サーバー連携

### クライアント LOD (Standalone)

- [ ] LOD レベル距離切替正常
- [ ] LOD1/2/3/IMPOSTOR メッシュ正常
- [ ] LOD レベル間遷移スムーズ (ポッピング低減)
- [ ] LOD シェーダー連動動作
- [ ] ローカル LOD キャッシュ (ディスク)
- [ ] 非同期 LOD 計算 (フレームレート影響なし)
- [ ] バニラサーバー接続時 Standalone 完全動作
- [ ] シングルプレイ完全動作
- [ ] LOD 有効時に描画距離 64 チャンクで安定

### Forge SimpleChannel ネットワーク

- [ ] HandshakePacket/Response 正常送受信
- [ ] Capability 交換正常
- [ ] サーバーMODあり → Enhanced Mode
- [ ] サーバーMODなし → Standalone (ABSENT 許可, タイムアウト)
- [ ] ネットワーク帯域適正

### サーバー側 LOD (Enhanced)

- [ ] ServerLodComputer 非同期計算動作
- [ ] LRU キャッシュ, メモリ上限遵守
- [ ] 差分圧縮送信動作
- [ ] 視線方向優先送信
- [ ] マルチプレイヤーキャッシュ共有

### サーバー最適化

- [ ] 移動予測先読み動作 (ヒット率 70%+)
- [ ] エンティティカリング同期動作
- [ ] サーバー CPU/メモリ負荷許容範囲

### マルチプレイ

- [ ] 2人 / 10人 接続安定動作
- [ ] LOD キャッシュ共有動作
- [ ] サーバーリスタート後の再接続

---

## Phase 4 完了チェック: 次世代最適化

- [ ] GPU 駆動レンダリング (GL 4.3+) 動作, macOS CPU フォールバック維持
- [ ] Hi-Z Occlusion Culling 動作, カリングミスなし
- [ ] Temporal Reprojection 動作 (macOS OK), ゴースティング低減
- [ ] チェッカーボード動作 (macOS OK)
- [ ] Phase 3 比 30-50% FPS 向上 (GL 4.3+)

---

## Phase 5 完了チェック: Vulkan & 最先端

- [ ] Vulkan 1.2 初期化・描画動作
- [ ] SPIR-V シェーダーロード・実行
- [ ] macOS MoltenVK 経由動作
- [ ] Virtual Texture (GL 4.5+) 動作
- [ ] Mesh Shader (Vulkan/NV) 動作
- [ ] Async Compute (Vulkan) 動作

---

## 全体品質チェック

### コード品質

- [ ] 全ファイルに KDoc ドキュメント
- [ ] クライアント専用コードに `@OnlyIn(Dist.CLIENT)` 付与
- [ ] サーバー専用コードがクライアントから参照されない
- [ ] メモリリークなし (プロファイラ確認)
- [ ] スレッドセーフティ確保
- [ ] エラーハンドリング適切 (クラッシュではなくフォールバック)

### 他 MOD 非依存

- [ ] build.gradle に Sodium/Embeddium/Iris/Oculus/VulkanMod/Continuity/CTM 依存なし
- [ ] import 文に上記 MOD パッケージなし
- [ ] Forge API + Kotlin for Forge + LWJGL 以外の外部依存なし

### core/ / forge/ 分離

- [ ] core/ → forge/ の import がゼロ
- [ ] client/ → forge/ の import がゼロ
- [ ] server/ → forge/ の import がゼロ
- [ ] forge/ → core/, client/, server/ の依存方向が正しい

### Sodium/Embeddium 全機能網羅

- [ ] 地形レンダラー書き換え
- [ ] 即時モード最適化 (エンティティ, GUI, ブロックエンティティ)
- [ ] Compact Vertex Format, Chunk Face Culling, Fog Occlusion
- [ ] 可視テクスチャのみアニメーション
- [ ] マルチスレッドチャンクビルド, Multi-Draw Rendering
- [ ] Draw Batch Caching, Quad 分割半透明ソート
- [ ] Biome Blending, Cloud Rendering 改善
- [ ] Entity/Particle/Block Entity Distance Culling, Nametag Culling
- [ ] Fast Models, Font Shadow Toggle, Borderless Fullscreen
- [ ] Chunks Fade In, FPS Viewer 拡張
- [ ] Driver Workarounds, Memory Tracing
- [ ] テキスト最適化, Entity Vertex Sort, Particle 最適化
- [ ] Upload Buffer, Virtual Memory, Chunk Upload Size Estimation
- [ ] フレームレート非依存タスクスケジューラ

### 設定画面全タブ

- [ ] 一般, 品質, パフォーマンス, シェーダー, LOD, テクスチャ, サーバー, 詳細

### Forge 1.20.1 MOD エコシステム共存

- [ ] **Create** 共存OK
- [ ] **JEI** 共存OK
- [ ] **Jade / HWYLA** 共存OK
- [ ] **Starlight** 共存OK
- [ ] **FerriteCore** 共存OK
- [ ] **Supplementaries** 共存OK
- [ ] **Farmer's Delight** 共存OK

### クロスプラットフォーム最終確認

- [ ] Windows + NVIDIA: 全機能動作, 最大パフォーマンス
- [ ] Windows + AMD: 全機能動作
- [ ] Windows + Intel: 全機能動作, フォールバック適切
- [ ] Linux + NVIDIA: 全機能動作
- [ ] Linux + AMD (Mesa): 全機能動作
- [ ] Linux + Intel (Mesa): 全機能動作, フォールバック適切
- [ ] macOS + Apple Silicon M1/M2/M3: GL 4.1 フォールバック適用, 全機能動作
- [ ] 全プラットフォーム: シェーダーパック, CTM, PBR, LOD, サーバー連携動作
