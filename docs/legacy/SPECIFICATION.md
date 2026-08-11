# NovaCraft Renderer - 仕様書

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


> Minecraft 軽量化 & シェーダー統合 MOD
> 対象: Claude Code での開発利用
> 最終更新: 2026-02-10

---

## 1. プロジェクト概要

### 1.1 目的

Minecraft Java Edition 向けに、**レンダリング最適化・シェーダー・LOD** を統合した単一 MOD を開発する。
VulkanMod 相当のレンダリングバックエンド置換を自前実装し、Iris/OptiFine 互換のシェーダーパイプラインを内蔵する。
Sodium / Embeddium の全機能を包含し、他 MOD への依存をゼロにする。

### 1.2 基本方針

- **他 MOD 非依存**: Sodium, Embeddium, Iris, Oculus, VulkanMod, Continuity, ConnectedTexturesMod 等に依存しない。不足機能はそれらを参考に自前実装する
- **ユニファイド JAR**: クライアント / サーバー / シングル / マルチ を 1 つの JAR で対応
- **クロスプラットフォーム**: Windows, Linux, macOS (Apple Silicon 最適化含む) で最大パフォーマンスを発揮
- **サーバー連携**: サーバーに MOD がある場合、LOD 計算やチャンク最適化をサーバー側で補助
- **クライアント単体動作**: バニラサーバーでも全機能が動作 (サーバー連携機能を除く)
- **既存資産活用**: 現在作成中のメニュー・設定画面等の実装を最大限再利用する
- **マルチローダー戦略**: 初期は Forge 1.20.1 に集中し、将来 NeoForge / Fabric に展開

### 1.3 対象環境

| 項目 | 仕様 |
|---|---|
| Minecraft | Java Edition **1.20.1** |
| MOD Loader | **Forge 47.x** (初期ターゲット) |
| 将来対応 Loader | NeoForge (1.21.x), Fabric (1.21.x) |
| 言語 | Kotlin (主), Java (Mixin, Forge イベント等) |
| ビルド | Gradle (Kotlin DSL) + ForgeGradle 6.x + MixinGradle |
| 最低 GPU | OpenGL 3.3 対応 |
| 推奨 GPU | OpenGL 4.5+ / Vulkan 1.2+ |
| macOS | OpenGL 4.1 (MoltenVK 経由で Vulkan 機能拡張) |
| Java | Java 17 (Minecraft 1.20.1 要件) |

### 1.4 マルチローダー戦略

```
Phase A (現在): Forge 1.20.1 単体
  └── ForgeGradle + Mixin + Forge Event System + Kotlin for Forge

Phase B (将来): マルチローダー化
  ├── common/          # Loader 非依存コード (レンダリング, LOD, シェーダー等)
  ├── forge/           # Forge 1.20.1 固有
  ├── neoforge/        # NeoForge 1.21.x 固有
  └── fabric/          # Fabric 1.21.x 固有
```

Phase A 段階でも **core/ (Loader非依存) と forge/ (Forge固有) を明確に分離** しておき、将来のマルチローダー化を容易にする。

---

## 2. アーキテクチャ

### 2.1 パッケージ構成

```
com.novacraft/
├── core/                       # Loader 非依存 (将来 common/ に昇格)
│   ├── config/                 # コンフィグデータモデル
│   │   ├── RenderConfig.kt
│   │   ├── ShaderConfig.kt
│   │   ├── LodConfig.kt
│   │   └── ServerConfig.kt
│   ├── network/                # ネットワークプロトコル (抽象)
│   │   ├── PacketDefinitions.kt
│   │   ├── HandshakePacket.kt
│   │   ├── LodDataPacket.kt
│   │   ├── ChunkPriorityPacket.kt
│   │   └── ConfigSyncPacket.kt
│   ├── lod/                    # LOD 共通定義
│   │   ├── LodLevel.kt
│   │   ├── LodMeshData.kt
│   │   ├── MeshSimplifier.kt
│   │   └── ChunkLodMetadata.kt
│   └── util/
│       ├── MathUtil.kt
│       ├── CompressionUtil.kt
│       └── PlatformDetector.kt
│
├── client/                     # クライアント専用 (@OnlyIn(Dist.CLIENT))
│   ├── render/
│   │   ├── backend/            # レンダリングバックエンド抽象化
│   │   │   ├── RenderBackend.kt
│   │   │   ├── GL33Backend.kt
│   │   │   ├── GL41Backend.kt
│   │   │   ├── GL43Backend.kt
│   │   │   ├── GL45Backend.kt
│   │   │   ├── VulkanBackend.kt           # 将来
│   │   │   └── BackendSelector.kt
│   │   ├── terrain/
│   │   │   ├── ChunkRenderer.kt
│   │   │   ├── ChunkMeshBuilder.kt
│   │   │   ├── ChunkSortManager.kt
│   │   │   ├── GreedyMesher.kt
│   │   │   ├── RegionManager.kt
│   │   │   ├── RenderSection.kt
│   │   │   ├── TranslucencySorter.kt
│   │   │   └── VertexFormat.kt
│   │   ├── entity/
│   │   │   ├── EntityRenderer.kt
│   │   │   ├── EntityBatcher.kt
│   │   │   └── EntityCulling.kt
│   │   ├── particle/
│   │   │   ├── ParticleRenderer.kt
│   │   │   └── ParticleCulling.kt
│   │   ├── pipeline/
│   │   │   ├── RenderPipeline.kt
│   │   │   ├── ImmediateModeOptimizer.kt
│   │   │   ├── DrawBatchCache.kt
│   │   │   └── MultiDrawBatch.kt
│   │   ├── culling/
│   │   │   ├── FrustumCuller.kt
│   │   │   ├── OcclusionCuller.kt
│   │   │   ├── FogOcclusion.kt
│   │   │   ├── EntityDistanceCulling.kt
│   │   │   └── ParticleDistanceCulling.kt
│   │   └── buffer/
│   │       ├── BufferManager.kt
│   │       ├── UploadBuffer.kt
│   │       ├── StagingBuffer.kt
│   │       └── MemoryTracer.kt
│   ├── shader/
│   │   ├── pipeline/
│   │   │   ├── ShaderPipeline.kt
│   │   │   ├── ShaderPass.kt
│   │   │   ├── ShaderProgram.kt
│   │   │   ├── DeferredPipeline.kt
│   │   │   └── ForwardPipeline.kt
│   │   ├── pack/
│   │   │   ├── ShaderPackLoader.kt
│   │   │   ├── ShaderPackParser.kt
│   │   │   ├── ShaderPackConfig.kt
│   │   │   └── ShaderProperties.kt
│   │   ├── transform/
│   │   │   ├── ShaderTransformer.kt
│   │   │   ├── GlslPreprocessor.kt
│   │   │   ├── CompatTransformer.kt
│   │   │   └── PlatformTransformer.kt
│   │   ├── uniform/
│   │   │   ├── UniformManager.kt
│   │   │   ├── WorldUniforms.kt
│   │   │   └── CameraUniforms.kt
│   │   ├── framebuffer/
│   │   │   ├── FramebufferManager.kt
│   │   │   ├── GBuffer.kt
│   │   │   ├── ShadowFramebuffer.kt
│   │   │   └── ColorBuffer.kt
│   │   └── effect/
│   │       ├── ShadowRenderer.kt
│   │       ├── BloomEffect.kt
│   │       ├── MotionBlur.kt
│   │       ├── DepthOfField.kt
│   │       ├── SSAO.kt
│   │       ├── SSR.kt
│   │       └── VolumetricLight.kt
│   ├── texture/
│   │   ├── atlas/
│   │   │   ├── TextureAtlasManager.kt
│   │   │   ├── SpriteAnimationOptimizer.kt
│   │   │   └── MipmapGenerator.kt
│   │   ├── ctm/
│   │   │   ├── CTMManager.kt
│   │   │   ├── CTMRenderer.kt
│   │   │   ├── OptiFineFormatParser.kt
│   │   │   ├── ContinuityFormatParser.kt
│   │   │   ├── CTMTypes.kt
│   │   │   ├── EmissiveTextureRenderer.kt
│   │   │   └── CustomBlockLayers.kt
│   │   ├── pbr/
│   │   │   ├── PBRManager.kt
│   │   │   ├── NormalMapLoader.kt
│   │   │   ├── SpecularMapLoader.kt
│   │   │   ├── HeightMapLoader.kt
│   │   │   └── PBRTextureFormat.kt
│   │   └── highres/
│   │       ├── HighResManager.kt
│   │       ├── TextureStreamingManager.kt
│   │       └── AnisotropicFiltering.kt
│   ├── lod/
│   │   ├── ClientLodManager.kt
│   │   ├── ClientLodRenderer.kt
│   │   ├── LocalLodCache.kt
│   │   ├── LodMeshGenerator.kt
│   │   ├── LodShaderIntegration.kt
│   │   └── ImpostorRenderer.kt
│   ├── gui/                    # UI (既存実装を活用)
│   │   ├── SettingsScreen.kt              # ※既存の設定画面を拡張
│   │   ├── VideoSettingsTab.kt
│   │   ├── ShaderSettingsTab.kt
│   │   ├── LodSettingsTab.kt
│   │   ├── PerformanceSettingsTab.kt
│   │   ├── ServerSettingsTab.kt
│   │   ├── ShaderPackSelectionScreen.kt
│   │   └── widgets/                       # ※既存のウィジェットを再利用
│   └── platform/
│       ├── AppleSiliconOptimizer.kt
│       ├── NvidiaOptimizer.kt
│       ├── AmdOptimizer.kt
│       └── IntelOptimizer.kt
│
├── server/
│   ├── lod/
│   │   ├── ServerLodManager.kt
│   │   ├── ServerLodComputer.kt
│   │   ├── LodCacheManager.kt
│   │   ├── PriorityChunkScheduler.kt
│   │   └── DeltaChunkEncoder.kt
│   ├── optimization/
│   │   ├── PredictiveChunkLoader.kt
│   │   ├── EntityCullingSync.kt
│   │   └── ChunkPriorityManager.kt
│   └── network/
│       ├── ServerNetworkHandler.kt
│       └── PlayerCapabilityTracker.kt
│
├── forge/                      # ★ Forge 1.20.1 固有 (将来分離対象)
│   ├── NovaCraftMod.kt                    # @Mod エントリポイント
│   ├── ForgeClientSetup.kt               # FMLClientSetupEvent
│   ├── ForgeServerSetup.kt               # FMLDedicatedServerSetupEvent
│   ├── ForgeCommonSetup.kt               # FMLCommonSetupEvent
│   ├── ForgeConfigBridge.kt              # ForgeConfigSpec ↔ 内部Config変換
│   ├── ForgeNetworkBridge.kt             # SimpleChannel ↔ 内部ネットワーク変換
│   ├── ForgeEventHandler.kt              # @SubscribeEvent (ゲームイベント)
│   ├── ForgeRenderEventHandler.kt        # @SubscribeEvent (レンダリング)
│   └── ForgeModCompat.kt                 # Forge MOD 互換性
│
└── mixin/
    ├── client/
    │   ├── MixinLevelRenderer.java
    │   ├── MixinGameRenderer.java
    │   ├── MixinChunkRenderDispatcher.java
    │   ├── MixinBlockEntityRenderDispatcher.java
    │   ├── MixinParticleEngine.java
    │   ├── MixinTextureAtlas.java
    │   ├── MixinMinecraft.java
    │   └── MixinWindow.java
    └── server/
        └── MixinMinecraftServer.java
```

### 2.2 core/ と forge/ の分離ルール

将来のマルチローダー化のため厳守する。

| 配置先 | 含めるもの | 含めないもの |
|---|---|---|
| `core/` | アルゴリズム, データモデル, ユーティリティ | Forge/Fabric API の import |
| `client/` | レンダリング, GUI, テクスチャ処理 | Forge イベント直接参照 |
| `server/` | LOD 計算, 最適化ロジック | Forge イベント直接参照 |
| `forge/` | @Mod, @SubscribeEvent, ForgeConfigSpec, SimpleChannel | ビジネスロジック |
| `mixin/` | バニラ Minecraft コードへの注入 | Forge/Fabric API |

**ルール**: `core/`, `client/`, `server/` から `forge/` を import 禁止。依存は常に `forge/` → その他。

### 2.3 Forge 1.20.1 エントリポイント

```kotlin
@Mod(NovaCraftMod.MOD_ID)
class NovaCraftMod {
    companion object {
        const val MOD_ID = "novacraft"
    }

    init {
        val modBus = FMLJavaModLoadingContext.get().modEventBus
        modBus.addListener(ForgeCommonSetup::onCommonSetup)
        modBus.addListener(ForgeClientSetup::onClientSetup)
        modBus.addListener(ForgeServerSetup::onServerSetup)
        MinecraftForge.EVENT_BUS.register(ForgeEventHandler)
        MinecraftForge.EVENT_BUS.register(ForgeRenderEventHandler)

        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, ForgeConfigBridge.CLIENT_SPEC)
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, ForgeConfigBridge.SERVER_SPEC)
    }
}
```

### 2.4 Forge SimpleChannel ネットワーク

```kotlin
object ForgeNetworkBridge {
    private val CHANNEL = NetworkRegistry.newSimpleChannel(
        ResourceLocation(NovaCraftMod.MOD_ID, "main"),
        { "1.0" },
        { it == "1.0" || it == NetworkRegistry.ABSENT },  // MODなしサーバーOK
        { it == "1.0" || it == NetworkRegistry.ABSENT }   // MODなしクライアントOK
    )
    // → サーバーにMODがない場合、ハンドシェイクタイムアウトで Standalone Mode
}
```

### 2.5 サーバー・クライアント連携モデル

```
接続フロー (Forge SimpleChannel):
  1. Client → Server: HandshakePacket (タイムアウト 3秒)
  2a. Server応答あり → Enhanced Mode
  2b. Server応答なし/ABSENT → Standalone Mode (自動フォールバック)

Enhanced Mode: サーバーがLOD計算, 優先チャンク送信, キャッシュ共有
Standalone Mode: クライアント単体で全機能動作 (バニラサーバー対応)
```

### 2.6 レンダリングバックエンド階層

```
┌─────────────────────────────────────────────────────────┐
│ RenderBackend Interface  (core/ に配置)                  │
├────────────┬────────────┬──────────┬──────────┬─────────┤
│ GL33       │ GL41       │ GL43     │ GL45     │ Vulkan  │
│ (最低保証)  │ (macOS)    │ (Compute)│ (DSA)    │ (将来)   │
├────────────┴────────────┴──────────┴──────────┴─────────┤
│ BackendSelector: OS, GPU, ドライバ, 拡張を検出し最適選択  │
└─────────────────────────────────────────────────────────┘
```

---

## 3. 機能仕様

### 3.1 レンダリング最適化 (Sodium/Embeddium 全機能)

参考: Sodium (CaffeineMC), Embeddium (FiniteReality, Forge 1.20.1 版), Embeddium++ (Chloride)

#### 地形レンダリング
- マルチスレッド非同期メッシュビルド (フレームレート非依存スケジューラ)
- Greedy Meshing, Compact Vertex Format, Region ベースメモリ管理
- Multi-Draw Indirect (GL 4.3+), Draw Batch Caching
- Quad 分割半透明ソート, Chunk Face Culling, Biome Blending, Fog Occlusion

#### エンティティ・パーティクル
- Entity/Block Entity/Particle Distance Culling, Nametag Culling
- Entity Batching, Entity Vertex Sort 高速化, Particle Rendering 最適化

#### 即時モード
- GUI, ブロックエンティティ等の最適化, テキスト最適化, Sprite Animation 最適化

#### カリング
- Frustum / Occlusion (グラフベース) / Fog Occlusion
- GPU Frustum Culling (GL 4.3+), Software Occlusion (macOS フォールバック)

#### メモリ・バッファ
- Upload Buffer 最適化, Memory Tracing, Virtual Memory 最適化, Chunk Upload Size Estimation

#### その他
- Cloud Rendering, Fast Models, Font Shadow Toggle, Borderless Fullscreen
- Chunks Fade In, FPS Viewer 拡張, Driver Workarounds

### 3.2 シェーダーシステム (Iris/Oculus 相当)

- OptiFine / Iris シェーダーパックフォーマット完全互換
- Shadow / GBuffer / Deferred / Composite / Final パス
- CSM, SSAO, SSR, Volumetric Light, DoF, Motion Blur, Bloom, Tone Mapping
- PBR マテリアル (LabPBR / OldPBR), カスタムテクスチャ (noisetex等)
- macOS GLSL #version 410 制約対応のコード変換

### 3.3 Connected Textures (CTM)

- OptiFine CTM / Continuity 拡張 / ConnectedTexturesMod (Chisel) 全フォーマット
- ctm, ctm_compact, horizontal, vertical, h+v, top, random, repeat, fixed, overlay系全種
- Emissive Textures, Custom Block Layers, ガラス板カリング Fix

### 3.4 PBR / 高解像度テクスチャ / バンプマップ

- LabPBR / OldPBR, Normal Map, Specular Map, Height Map, POM
- 16x～2048x テクスチャ, VRAM 動的管理, Anisotropic Filtering, ステッチング修正

### 3.5 LOD システム

- 5段階 LOD (FULL → LOD1/2/3 → IMPOSTOR), シェーダー連動
- Standalone Mode (クライアント単体), Enhanced Mode (サーバー連携)
- サーバー: LOD事前計算, 優先送信, キャッシュ共有, 差分圧縮, 移動予測先読み

### 3.6 設定 UI

既存実装を拡張。Forge 1.20.1 では AbstractWidget / Screen ベース。
タブ: 一般, 品質, パフォーマンス, シェーダー, LOD, テクスチャ, サーバー, 詳細

---

## 4. ビルド構成

### 4.1 build.gradle.kts

```kotlin
plugins {
    id("net.minecraftforge.gradle") version "6.+"
    id("org.spongepowered.mixin") version "0.7.+"
    kotlin("jvm") version "1.9.+"
    kotlin("plugin.serialization") version "1.9.+"
}

minecraft {
    mappings("official", "1.20.1")
    runs {
        create("client") { /* ... */ }
        create("server") { /* ... */ }
    }
}

dependencies {
    minecraft("net.minecraftforge:forge:1.20.1-47.3.0")
    annotationProcessor("org.spongepowered:mixin:0.8.5:processor")
    implementation("thedarkcolour:kotlinforforge:4.10.0")
    // 外部MOD依存なし
}

mixin {
    add(sourceSets.main.get(), "novacraft.refmap.json")
    config("novacraft.mixins.json")
    config("novacraft.client-mixins.json")
}
```

### 4.2 mods.toml

```toml
modLoader = "kotlinforforge"
loaderVersion = "[4,)"
license = "All Rights Reserved"

[[mods]]
modId = "novacraft"
version = "${version}"
displayName = "NovaCraft Renderer"

[[dependencies.novacraft]]
modId = "forge"
mandatory = true
versionRange = "[47,)"

[[dependencies.novacraft]]
modId = "minecraft"
mandatory = true
versionRange = "[1.20.1,1.20.2)"

[[dependencies.novacraft]]
modId = "kotlinforforge"
mandatory = true
versionRange = "[4.10.0,)"
```

---

## 5. 技術優先度マトリクス (Phase 1-3 完了後)

| 優先順 | 技術 | 効果 | GPU要件 | Phase |
|---|---|---|---|---|
| 1st | GPU駆動レンダリング | ★★★★★ | GL 4.3+ | Phase 4 |
| 2nd | Hi-Z Occlusion Culling | ★★★★☆ | GL 4.3+ | Phase 4 |
| 3rd | Temporal Reprojection | ★★★★☆ | GL 3.3+ | Phase 4 |
| 4th | チェッカーボード | ★★★☆☆ | GL 3.3+ | Phase 4 |
| 5th | Virtual Texture | ★★★☆☆ | GL 4.5+ | Phase 5 |
| 6th | Mesh Shader | ★★★★★ | Vulkan | Phase 5 |
| 7th | Async Compute | ★★★★☆ | Vulkan | Phase 5 |

---

## 6. MOD 互換性

### 非互換 (警告表示)
Embeddium, Oculus, OptiFine, Rubidium, ConnectedTexturesMod

### 共存可能
Starlight, FerriteCore, Jade/HWYLA, JEI/REI, Create, Supplementaries 等

### 参考実装
Sodium, Embeddium (Forge 1.20.1), Iris, Oculus, VulkanMod, Continuity, ConnectedTexturesMod, MoltenVK, ShaderDoc (shaderLABS)
