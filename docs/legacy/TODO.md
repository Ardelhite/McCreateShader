# NovaCraft Renderer - TODO リスト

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


> 開発タスク一覧 (Claude Code 用)
> ターゲット: Forge 1.20.1 (47.x) / 将来: NeoForge, Fabric
> 最終更新: 2026-02-10

---

## Phase 1: 基盤構築 & レンダリングエンジン

> 目標: Forge 1.20.1 で Sodium/Embeddium 相当の地形レンダリング最適化を自前実装

### 1.1 プロジェクト基盤 (Forge 1.20.1)

- [ ] Gradle プロジェクト構成 (ForgeGradle 6.x + MixinGradle + Kotlin)
- [ ] build.gradle.kts: Forge 1.20.1-47.3.0 依存設定
- [ ] mods.toml: modLoader=kotlinforforge, Forge/MC バージョン制約
- [ ] Kotlin for Forge (4.10.0) 統合確認
- [ ] パッケージ構成の作成 (core / client / server / forge / mixin)
- [ ] **core/ と forge/ の分離ルール遵守** (core/ から forge/ を import しない)
- [ ] forge/NovaCraftMod.kt: @Mod エントリポイント
- [ ] forge/ForgeCommonSetup.kt: FMLCommonSetupEvent ハンドラ
- [ ] forge/ForgeClientSetup.kt: FMLClientSetupEvent ハンドラ
- [ ] forge/ForgeServerSetup.kt: FMLDedicatedServerSetupEvent ハンドラ
- [ ] forge/ForgeEventHandler.kt: @SubscribeEvent ゲームイベント
- [ ] forge/ForgeRenderEventHandler.kt: RenderLevelStageEvent 等
- [ ] forge/ForgeConfigBridge.kt: ForgeConfigSpec ↔ 内部 Config 変換
- [ ] Mixin 設定 (novacraft.mixins.json + novacraft.client-mixins.json)
- [ ] 既存の設定画面・メニュー実装の統合
- [ ] 既存ウィジェット (Slider, Toggle, Dropdown 等) の再利用基盤
- [ ] core/config/: 内部コンフィグモデル (RenderConfig, ShaderConfig, LodConfig)
- [ ] PlatformDetector 実装 (OS, GPU, GL バージョン, 拡張検出)

### 1.2 レンダリングバックエンド

- [ ] RenderBackend インターフェース設計 (core/ に配置)
  - [ ] init(), dispose()
  - [ ] createBuffer(), deleteBuffer(), updateBuffer()
  - [ ] createShaderProgram(), deleteShaderProgram()
  - [ ] submitDrawCall(), submitMultiDraw()
  - [ ] dispatchCompute() (GL 4.3+)
  - [ ] capabilities() (対応機能クエリ)
- [ ] GL33Backend (最低保証)
- [ ] GL41Backend (macOS)
- [ ] GL43Backend (Compute Shader, SSBO, Indirect Draw)
- [ ] GL45Backend (DSA, Sparse Texture)
- [ ] BackendSelector: OS/GPU/ドライバ/拡張に基づく自動選択
- [ ] ステートレス OpenGL 抽象化レイヤー (ThinGL 相当)

### 1.3 地形レンダリング (Sodium/Embeddium 相当)

- [ ] RenderSection: チャンクセクション (16³) 管理
- [ ] RegionManager: 8x4x8 リージョン管理
- [ ] VertexFormat: Compact Vertex Format
- [ ] ChunkMeshBuilder: マルチスレッド非同期メッシュビルド
  - [ ] フレームレート非依存タスクスケジューラ
  - [ ] Upload Size Estimation
- [ ] GreedyMesher: Greedy Meshing
- [ ] ChunkRenderer: 描画パイプライン
  - [ ] GL33: 個別ドローコール
  - [ ] GL43+: Multi-Draw Indirect
- [ ] DrawBatchCache: カメラ静止時バッチキャッシュ
- [ ] TranslucencySorter: Quad 分割半透明ソート
- [ ] Chunk Face Culling, Biome Blending
- [ ] Mixin: MixinLevelRenderer (地形レンダリング差し替え)
- [ ] Mixin: MixinChunkRenderDispatcher (チャンクビルド差し替え)

### 1.4 カリングシステム

- [ ] FrustumCuller: 視錐台カリング
- [ ] OcclusionCuller: グラフベースオクルージョン (Sodium 方式)
- [ ] FogOcclusion: 霧遮蔽カリング
- [ ] EntityDistanceCulling (設定可能)
- [ ] ParticleDistanceCulling (設定可能)
- [ ] macOS: Software Occlusion (64x64 CPU 深度バッファ)

### 1.5 エンティティ・パーティクル・即時モード

- [ ] EntityRenderer 最適化 + バッチ描画
- [ ] Entity Vertex Sort 高速化
- [ ] ParticleRenderer 最適化 + バッチ描画
- [ ] ImmediateModeOptimizer (GUI, ブロックエンティティ)
- [ ] テキストレンダリング最適化
- [ ] SpriteAnimationOptimizer: 可視テクスチャのみ更新
- [ ] Mixin: MixinBlockEntityRenderDispatcher
- [ ] Mixin: MixinParticleEngine

### 1.6 バッファ・メモリ管理

- [ ] BufferManager (VBO / VAO / UBO / SSBO 統合)
- [ ] UploadBuffer 最適化
- [ ] StagingBuffer
- [ ] MemoryTracer (デバッグモード)
- [ ] Virtual Memory 最適化

### 1.7 その他最適化機能

- [ ] Cloud Rendering 改善
- [ ] Fast Models (設定切替)
- [ ] Font Shadow Toggle
- [ ] Borderless Fullscreen
- [ ] Chunks Fade In
- [ ] FPS Viewer 拡張 (メモリ使用率, プレイ時間)
- [ ] Nametag Culling (設定可能)
- [ ] Driver Workarounds (NVIDIA/AMD/Intel)
- [ ] Mixin: MixinGameRenderer, MixinMinecraft, MixinWindow

### 1.8 設定 UI (Phase 1)

- [ ] 既存設定画面の統合・拡張 (Forge Screen ベース)
- [ ] 「一般」「品質」「パフォーマンス」「詳細」タブ
- [ ] forge/ForgeConfigBridge: ForgeConfigSpec との同期
- [ ] 設定のリアルタイム反映

### 1.9 MOD 互換性 (Phase 1)

- [ ] Forge Rendering Hooks 対応 (RenderLevelStageEvent)
- [ ] Forge Model System 尊重 (IModelData, BakedModel)
- [ ] 非互換 MOD 検出・警告 (Embeddium, Oculus, OptiFine, Rubidium)
- [ ] Create MOD との共存テスト (1.20.1 最重要 MOD)

### 1.10 プラットフォーム固有

- [ ] macOS: GL 4.1 制約下で全機能動作確認
- [ ] macOS: CPU 並列カリングフォールバック
- [ ] macOS: UBO Batching (SSBO 代替)
- [ ] Windows: NVIDIA ドライバ回避策
- [ ] Linux: Mesa/RADV ドライバ対応
- [ ] Intel iGPU: フォールバック確認

---

## Phase 2: シェーダーシステム & テクスチャ

> 目標: Iris/Oculus 相当のシェーダーと CTM/PBR/高解像度テクスチャを実装

### 2.1 シェーダーパイプライン

- [ ] ShaderPipeline 基盤
- [ ] ShaderProgram 管理 (コンパイル, リンク, キャッシュ)
- [ ] 全レンダリングパス (Shadow, GBuffer, Deferred, Composite, Final)
- [ ] FramebufferManager (GBuffer, Shadow FBO, ColorBuffer)
- [ ] UniformManager (World, Camera, カスタム)

### 2.2 シェーダーパック対応

- [ ] ShaderPackLoader / ShaderPackParser
- [ ] OptiFine フォーマット完全互換
- [ ] Iris 拡張フォーマット対応
- [ ] シェーダー設定 GUI, パック選択画面

### 2.3 シェーダーコード変換

- [ ] GlslPreprocessor (#include, #define)
- [ ] CompatTransformer (OptiFine→内部形式)
- [ ] PlatformTransformer (macOS GLSL #version 410)
- [ ] TerrainTransformer (地形レンダリング統合)

### 2.4 シェーダーエフェクト

- [ ] CSM, SSAO, SSR, Volumetric Light, DoF, Motion Blur, Bloom, Tone Mapping
- [ ] 水面反射・屈折

### 2.5 Connected Textures (CTM)

- [ ] OptiFine CTM フォーマットパーサー
- [ ] Continuity 拡張フォーマット
- [ ] 全 CTM タイプ (ctm, ctm_compact, horizontal, vertical, h+v, top, random, repeat, fixed, overlay系)
- [ ] Emissive Textures, Custom Block Layers, ガラス板カリング Fix

### 2.6 PBR テクスチャ

- [ ] LabPBR / OldPBR 自動検出
- [ ] Normal Map, Specular Map, Height Map, POM
- [ ] シェーダーパイプラインへの PBR データ受け渡し

### 2.7 高解像度テクスチャ

- [ ] 16x～2048x サポート
- [ ] VRAM 動的管理 (TextureStreamingManager)
- [ ] Mipmap 最適化, Anisotropic Filtering
- [ ] テクスチャステッチング修正

### 2.8 設定 UI (Phase 2)

- [ ] 「シェーダー」タブ, パック選択画面, パック固有設定
- [ ] 「テクスチャ」タブ (CTM, PBR, 高解像度)

---

## Phase 3: LOD & サーバー連携

> 目標: LOD システムとサーバー連携最適化を実装

### 3.1 クライアント LOD (Standalone Mode)

- [ ] ClientLodManager, LodMeshGenerator (全 LOD レベル)
- [ ] ClientLodRenderer, LodShaderIntegration
- [ ] LocalLodCache (ディスクキャッシュ)
- [ ] ImpostorRenderer (超遠景ビルボード)
- [ ] LOD レベル間スムーズ遷移

### 3.2 ネットワーク基盤 (Forge SimpleChannel)

- [ ] forge/ForgeNetworkBridge: SimpleChannel 登録
  - [ ] networkVersion: ABSENT 許可 (MODなしサーバー接続OK)
- [ ] HandshakePacket / HandshakeResponse
- [ ] Capability 交換, タイムアウト→Standalone フォールバック

### 3.3 サーバー側 LOD (Enhanced Mode)

- [ ] ServerLodComputer: 非同期 LOD 事前計算
- [ ] LodCacheManager: LRU キャッシュ, メモリ上限
- [ ] DeltaChunkEncoder: 差分圧縮
- [ ] PriorityChunkScheduler: 視線方向優先
- [ ] PlayerCapabilityTracker: プレイヤーごと能力管理

### 3.4 サーバー側最適化

- [ ] PredictiveChunkLoader: 移動予測先読み
- [ ] EntityCullingSync: カリング情報集約
- [ ] ChunkPriorityManager: マルチプレイヤー優先度

### 3.5 設定 UI (Phase 3)

- [ ] 「LOD」「サーバー」タブ

---

## Phase 4: 次世代最適化

> 前提: Phase 1-3 安定動作後

- [ ] GPU 駆動レンダリング (GL 4.3+) + macOS CPU フォールバック維持
- [ ] Hi-Z Occlusion Culling (GL 4.3+)
- [ ] Temporal Reprojection (GL 3.3+ / macOS OK)
- [ ] チェッカーボードレンダリング (GL 3.3+ / macOS OK)

---

## Phase 5: Vulkan & 最先端技術

> 前提: Phase 4 完了後

- [ ] VulkanBackend (LWJGL Vulkan) + macOS MoltenVK
- [ ] SPIR-V シェーダー (ビルド時 GLSL→SPIR-V 変換)
- [ ] Virtual Texture (GL 4.5+)
- [ ] Mesh Shader (Vulkan/NV 拡張)
- [ ] Async Compute (Vulkan)

---

## Phase B: マルチローダー展開

> 前提: Phase 1-3 が Forge 1.20.1 で安定後

- [ ] core/ → common/ モジュール昇格
- [ ] NeoForge 1.21.x 対応 (neoforge/ モジュール)
- [ ] Fabric 1.21.x 対応 (fabric/ モジュール)
- [ ] Architectury API 評価 or 手動マルチローダー構成
- [ ] 各 Loader での動作確認

---

## 継続タスク

### テスト
- [ ] 各プラットフォーム動作確認 (Windows, Linux, macOS Apple Silicon)
- [ ] NVIDIA / AMD / Intel GPU 動作確認
- [ ] 主要シェーダーパック互換性 (SEUS, BSL, Complementary 等)
- [ ] 高解像度テクスチャパック動作確認
- [ ] CTM リソースパック動作確認
- [ ] **Create MOD との共存テスト** (1.20.1 最重要)
- [ ] マルチプレイサーバー連携テスト
- [ ] メモリリーク検出

### ドキュメント
- [ ] API ドキュメント (KDoc)
- [ ] ユーザー向け設定ガイド
- [ ] サーバー管理者向けガイド

### リリース
- [ ] CurseForge / Modrinth ページ
- [ ] GitHub リポジトリ
- [ ] CI/CD (GitHub Actions)
