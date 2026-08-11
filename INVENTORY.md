# 既存Vulkan実装 棚卸しレポート

対象コミット: `dcf2a5c` (NeoForge 1.21.1 移行)
対象範囲: `src/main/java/com/novacraft/client/render/backend/vulkan/` (17ファイル / 2,375行) および関連する `BackendSelector` / `RenderBackend` / `PlatformDetector`
目的: NovaCraftShader として作り直すにあたり、何を移植し何を捨てるかを確定する
基準文書: Vulkan / MoltenVK API MOD 開発計画書（リポジトリ外）

---

## 1. 結論（先に要約）

| 項目 | 判定 |
|---|---|
| コンパイル | **通る** (`./gradlew compileJava` exit 0) |
| 実行された形跡 | **なし**。`backend/vulkan/` パッケージへの外部参照はゼロ件 |
| そのまま移植可能な行数 | **約200行** / 2,375行（VulkanUtil 全体、shaderc 呼び出し、swapchain の format 選択ロジック） |
| 実機で動作する見込み | **低い**。macOS では `vkCreateDevice` が `VK_ERROR_FEATURE_NOT_PRESENT` で失敗する可能性が高い（B2）。Wayland-only Linux では `vkCreateInstance` が失敗する（B4） |
| 計画書との整合 | **構造的に不整合**。OS名分岐・Graphics先行・capability非対応の3点で設計原則と正面から衝突 |

**このコードは「コンパイルが通る未検証の参考実装」であり、動作実績のある資産ではない。**
削除するが、Vulkan API の呼び出し順序の参考としてコミット `dcf2a5c` に残す。参照するには:

```bash
git show dcf2a5c:src/main/java/com/novacraft/client/render/backend/vulkan/VulkanSwapchain.java
```

作業ツリーの `legacy/vulkan-reference/` は移植作業中の手元コピーで、追跡していない。

---

## 2. 接続状態の実態

```
BackendSelector.select()
  ├─ macOS       → GL41Backend
  ├─ GL4.5/DSA   → GL45Backend
  ├─ GL4.3/CS    → GL43Backend
  ├─ GL4.1       → GL41Backend
  └─ else        → GL33Backend
                                    ← VulkanBackend はどの分岐からも返らない
```

- `VulkanBackend.init()` の呼び出し元が存在しない。
- `VulkanBackend.initSwapchain(surface, w, h)` は `VkSurfaceKHR` を外部から受け取る設計だが、**surface を生成するコードがプロジェクト内に一切ない**（GLFW の `glfwCreateWindowSurface` 相当の呼び出しなし）。Graphics 経路は入口から未完成。
- validation の有効化フラグ `novacraft.vulkan.validation` は `build.gradle` の `runs` に指定がないため、**開発実行時も常に false**。debug messenger は一度も生成されない。

---

## 3. 実行したら失敗する不具合

致命度順。行番号は `dcf2a5c` 時点。

### B1. 選択デバイスと queue family index が一致しない — `VulkanDevice.java:82, 104-130`

`scoreDevice()` が候補ごとに `findQueueFamilies()` を呼び、これがインスタンスフィールド `graphicsQueueFamily` / `presentQueueFamily` を副作用で書き換える。全候補のスコアリング後、フィールドには**最後に評価したデバイス**の値が残る。ベストデバイスが列挙順の最後でない限り、別デバイスの queue family index で `vkCreateDevice` を呼ぶことになる。

dGPU + iGPU のマルチGPU環境（Windows/Linux の一般的構成）で確実に発生する。

### B2. feature をサポート確認なしで要求 — `VulkanDevice.java:172-194`

```java
VkPhysicalDeviceFeatures features = ... .samplerAnisotropy(true).multiDrawIndirect(true);
VkPhysicalDeviceVulkan12Features v12 = ... .bufferDeviceAddress(true).descriptorIndexing(true);
```

`vkGetPhysicalDeviceFeatures` / `vkGetPhysicalDeviceFeatures2` による事前確認がない。MoltenVK は `multiDrawIndirect` を長らく非対応とし、`bufferDeviceAddress` にも制約がある。**macOS で `vkCreateDevice` が `VK_ERROR_FEATURE_NOT_PRESENT` を返して初期化失敗する可能性が高い。**

計画書 §2-3（capability-based設計）および §6（実デバイスの能力を返す）と正面から矛盾する。

### B3. presentation 対応を検証していない — `VulkanDevice.java:115-122`

```java
if ((queueFamilies.get(i).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0) {
    gfx = i;
    present = i;   // ← 無検証で graphics queue を present queue とみなす
    break;
}
```

`vkGetPhysicalDeviceSurfaceSupportKHR` を一度も呼んでいない。加えて、device 選択時点では surface がまだ存在しない設計順序になっているため、そもそも正しく検証できない。graphics queue が present 非対応の構成で `vkQueuePresentKHR` が validation error を出す。

### B4. surface extension を可用性確認なしで要求 — `VulkanInstance.java:43-50`

```java
String os = System.getProperty("os.name", "").toLowerCase();
if (os.contains("win"))       extensions.add("VK_KHR_win32_surface");
else if (os.contains("mac"))  extensions.add("VK_EXT_metal_surface");
else                          extensions.add("VK_KHR_xlib_surface");
```

Wayland-only の Linux 環境には `VK_KHR_xlib_surface` が存在せず、`vkCreateInstance` が `VK_ERROR_EXTENSION_NOT_PRESENT` で失敗する。
計画書 §2-3（OS名による固定分岐を避ける）および §5.1（Wayland/X11 を機能検出する）に違反。

### B5. validation 有効時に debug_utils を無検証で要求 — `VulkanInstance.java:59-61`

レイヤーの存在は `isValidationLayerAvailable()` で確認しているのに、`VK_EXT_debug_utils` extension は無条件で追加している。Validation Layers 未インストール環境で `-Dnovacraft.vulkan.validation=true` を付けると instance 生成が失敗する。確認とフォールバックの粒度が揃っていない。

### B6. swapchain 再生成時に descriptor pool を更新しない — `VulkanBackend.java:131-157`

`recreateSwapchain()` は framebuffer / renderPass / depthImage / swapchain を作り直すが、`descriptor.createPool(imageCount)` / `allocateSets(imageCount)` を再実行しない。リサイズで swapchain image 数が変わると descriptorSets が不足し、`getDescriptorSet(index)` が `ArrayIndexOutOfBoundsException`。

同メソッド内の `long surface = 0; // surface persists` は未使用のデッド変数。また `oldSwapchain` に `VK_NULL_HANDLE` を渡すため、再生成が非効率で一部ドライバでは失敗する。

### B7. renderFinished セマフォの個数設計が誤り — `VulkanSync.java:19-21, 94`

`renderFinishedSemaphores` を `MAX_FRAMES_IN_FLIGHT`(=2) 個で持ち `currentFrame` で添字している。present 用のセマフォは acquire した **swapchain image に紐づく**ため、swapchain image 数だけ必要。これは既知のバグパターンで、Validation Layers が `VUID-vkQueuePresentKHR-pWaitSemaphores` 系で警告する。

### B8. host-visible 書き込みの flush 欠落とサイズ超過検出なし — `VulkanBuffer.java:61-75`

```java
ByteBuffer mapped = pData.getByteBuffer(0, (int) size);
mapped.put(data);
mapped.flip();          // ← マップ領域の position 変更は Vulkan 側に何ら影響しない無意味な行
vkUnmapMemory(...);
```

- `data.remaining() > size` のとき `BufferOverflowException`。事前検証なし。
- `HOST_COHERENT` でないメモリタイプに対して `vkFlushMappedMemoryRanges` を呼んでいないため、書き込みが GPU から見えない。現状は呼び出し側が常に COHERENT を渡しているため露見していないが、契約として不完全。
- `(int) size` のキャストで 2GB 超のバッファが破綻する。

### B9. depth image のレイアウト遷移で aspectMask が COLOR 固定 — `VulkanImage.java:135`

`transitionLayout()` は `aspectMask` を `VK_IMAGE_ASPECT_COLOR_BIT` にハードコードしている。`depthImage` は `createView(VK_IMAGE_ASPECT_DEPTH_BIT)` で作られるため、深度イメージに対して呼ぶと不正なバリアになる。

### B10. staging 転送ごとに `vkQueueWaitIdle` — `VulkanCommandPool.java:87`

`submitSingleTimeCommand()` が毎回キュー全体を同期している。計画書 §7.3「`deviceWaitIdle` の常用は避け、テスト・終了・障害復旧に限定する」の趣旨に反する。fence ベースに置き換える必要がある。

### B11. shaderc コンパイラをシェーダー1本ごとに生成・破棄 — `VulkanShader.java:36, 78`

`shaderc_compiler_initialize()` / `shaderc_compiler_release()` を `compileGlslToSpirv()` の呼び出しごとに実行。キャッシュ機構が皆無で、計画書 §8.2 が求める cache key（source hash / compiler version / target env / device identity）の概念が存在しない。また `int warnings = 0; // could parse from result` という未実装の痕跡が残っている。

### B12. shutdown の二重呼び出しで JVM crash の恐れ — `VulkanBackend.java:84-88, 160-178`

`init()` の catch 節で `shutdown()` を呼んでから例外を再送出する。呼び出し側が再度 `shutdown()` すると、`VulkanDevice.destroy()` が `device` を null にした後に他の `destroy()` が `getDevice()` の null を `vkDestroyX` へ渡す。各ハンドルは NULL_HANDLE ガードがあるが、**device 自体の null チェックがないメソッドが複数ある**ため順序次第でネイティブクラッシュする。

### B13. エラー情報が VkResult 文字列のみ — `VulkanUtil.java:17-21`

`vkCheck()` が `RuntimeException` を一律送出する。計画書 §14 が求める「欠けている extension/feature、native load error、選択された fallback、解決候補」の提示ができない。

### B14. RenderBackend への適合が破綻している — `VulkanBackend.java:180-248`

GL 向けに設計された `RenderBackend` インターフェースに Vulkan を無理に嵌めた結果:

- `createBuffer()` が常に `0` を返すプレースホルダ
- `drawElements()` / `multiDrawElementsBaseVertex()` / 全 state 管理メソッドが no-op
- `dispatchCompute()` / `multiDrawElementsIndirect()` が実際に何もせず `true` を返す
- `supportsComputeShaders()` 等が実デバイス能力を見ずに定数を返す

呼び出し側から見ると「成功したのに何も起きない」API になっており、抽象化として機能していない。計画書 §4 の Public API（Capability / Compute / Resource / Graphics の分離）とは別物であり、流用できない。

---

## 4. 計画書との構造的な衝突

| # | 計画書の要求 | 既存コードの状態 | 該当箇所 |
|---|---|---|---|
| 1 | §2-3 OS名/ベンダ名による固定分岐を避ける | `os.name` 分岐が3箇所 | `VulkanInstance:43`, `BackendSelector:47`, `MoltenVKSupport:32` |
| 2 | §6 capability 状態機械 (UNAVAILABLE/AVAILABLE/ENABLED/DEGRADED/FAILED) | 存在しない | — |
| 3 | §5 `VulkanPlatform` インターフェース | 存在しない | — |
| 4 | §2-1 Compute から始める | Graphics (swapchain/renderpass/framebuffer) を先に実装 | 全体構成 |
| 5 | §6 Compute で presentation/graphics queue を必須にしない | device 選択で `VK_KHR_swapchain` を必須条件にしている | `VulkanDevice:132-147` |
| 6 | §6 選択理由と除外理由を診断レポートへ残す | スコアのみ、理由は記録しない | `VulkanDevice:77-102` |
| 7 | §4 Diagnostics 層 (ValidationMessageCollector / CapabilityReporter / GpuCrashContext) | LOGGER 出力のみ。JSON Lines なし、capabilities.json なし | `VulkanInstance:124-133` |
| 8 | §5.3 ネイティブライブラリ配布 | 計画なし。LWJGL vulkan は header-only でシステム loader 依存 | `build.gradle` |
| 9 | §7.1 タイムアウト付き shutdown、所有関係の明示 | 素の `vkDeviceWaitIdle`、所有関係が暗黙 | `VulkanBackend:160-178` |
| 10 | §7.2 リーク検出、明示的 close | なし | — |
| 11 | §7.3 Synchronization2 を capability で切り替え | 常に旧 API | `VulkanImage:161` |
| 12 | §8.2 SPIR-V reflection、pipeline cache | なし。descriptor binding は terrain 用に 2 個ハードコード | `VulkanDescriptor:30-58` |
| 13 | §9 Sodium/Iris との統合境界 | なし | — |
| 14 | §11 TestController / artifact 収集 | なし | — |

---

## 5. NovaCraftShader へ移植する資産

| 対象 | 移植方針 |
|---|---|
| `VulkanUtil.vkResultToString()` | **そのまま移植**。VkResult の網羅を Vulkan 1.3 相当まで拡張し、`VK_ERROR_INCOMPATIBLE_DISPLAY_KHR` 等を追加 |
| `VulkanUtil.findMemoryType()` | **そのまま移植**。実装は正しい |
| `VulkanShader.compileGlslToSpirv()` | **手順を移植**。shaderc の呼び出し順序は正しい。コンパイラインスタンスの再利用とキャッシュ層を追加する |
| `VulkanSwapchain` の format / present mode 選択 | **Phase 3 で参考にする**。ロジック自体は定石どおり |
| `VulkanCommandPool.submitSingleTimeCommand()` | **骨格を移植**。`vkQueueWaitIdle` を fence 待ちに置換 |
| `MoltenVKSupport` の定数 | **定数のみ移植**。`VK_KHR_portability_enumeration` / `VK_KHR_portability_subset` の名前と `VK_INSTANCE_CREATE_ENUMERATE_PORTABILITY_BIT_KHR = 0x1` |
| `build.gradle` の LWJGL 依存指定 | **そのまま流用**。vulkan は header-only で natives 不要、shaderc は 4 プラットフォーム分の natives 指定という構成は正しい |

## 6. 破棄するもの

| 対象 | 理由 |
|---|---|
| `VulkanBackend` | RenderBackend への適合が破綻（B14）。計画書の Public API 設計と別物 |
| `VulkanDevice` の選択・feature 有効化ロジック | B1 / B2 / B3。capability-based に全面書き直し |
| `VulkanInstance` の extension 決定ロジック | B4 / B5。`VulkanPlatform` へ移動 |
| `VulkanDescriptor` | terrain 用 2 binding のハードコード。SPIR-V reflection ベースへ置換 |
| `VulkanSync` | セマフォの個数設計が誤り（B7）。Synchronization2 対応も必要 |
| `BackendSelector` の OS 分岐 | §2-3 違反 |
| `PlatformDetector.isMacOS()` への依存 | capability 検出へ置換 |

---

## 7. Phase 0 最大リスクの検証結果（解決済み）

計画書 §15 のリスク表に照らすと、最大の未知は **「素の macOS で Vulkan instance / device がそもそも作れるか」** であった。実機検証の結果、**解決した**。

### 7.1 MoltenVK の配布経路

LWJGL は `org.lwjgl:lwjgl-vulkan:3.3.3:natives-macos-arm64` / `:natives-macos` として **`libMoltenVK.dylib` 本体を Maven Central で配布している**（arm64 版 5.6MB、x64 版 6.2MB）。`VK.create()` の macOS 分岐は `Library.loadNative(VK.class, "org.lwjgl.vulkan", "MoltenVK", true)` — 第4引数の `true` が bundled 指定 — で、この dylib を自動展開してロードする。失敗時のみ `libvulkan.1.dylib` へフォールバックする。

したがって計画書 §5.3 の「MoltenVK を同梱または明確に解決する」は、natives 依存を追加するだけで満たせる。MOD 側で dylib を再配布する必要はない。

### 7.2 実機検証結果（Apple Silicon / macOS / LunarG SDK 未インストール）

```
platform moltenvk: ENABLED - Loaded via <lwjgl default search order>
instance API 1.2.261, instance extensions 14, layers 1
instance: ENABLED (5 extensions, 0 layers, createFlags 0x0)
device [0] <Apple Silicon GPU>  INTEGRATED_GPU  API 1.2.261  vendor 0x106B
  queue families: 4 x (GRAPHICS|COMPUTE|TRANSFER)
  device extensions: 85
```

（デバイス名は開発機の識別を避けて伏せてある。他はログのまま）

### 7.3 検証で判明した設計上の含意

| 観測 | 含意 |
|---|---|
| instance layers が `["MoltenVK"]` のみ。`VK_LAYER_KHRONOS_validation` なし | **macOS では Validation Layers が使えない。** MoltenVK は loader を介さず ICD として直接ロードされ、layer は loader の機能だから。計画書 §11.5 の validation テストは macOS では縮退させ、Windows/Linux を主戦場とする必要がある |
| `VK_KHR_portability_enumeration` が instance extension に**存在しない** | portability enumeration も loader の機能。`instanceCreateFlags` は `0x0` が正しい。旧コードのように無条件でフラグを立てると `VK_ERROR_INCOMPATIBLE_DRIVER` になる |
| `VK_EXT_debug_utils` は**存在する** | validation layer なしでも debug messenger は生成でき、MoltenVK 自身の general / performance メッセージは取得できる |
| `VK_KHR_portability_subset` はデバイス拡張として存在し、`pointPolygons` / `samplerMipLodBias` / `tessellationIsolines` / `tessellationPointMode` が false | 実在する capability gap。特に `samplerMipLodBias=false` は Minecraft のブロックアトラスが LOD bias を使うため Phase 4 以降で影響する |
| `multiDrawIndirect=true`、一方 `shaderFloat64` / `geometryShader` / `pipelineStatisticsQuery` は false | 旧コード B2 の無条件 feature 有効化はこの開発機では偶然通るが、feature ごとにサポート状況が割れているため設計としては危険なまま |

### 7.4 派生して判明した問題: 依存が実行時クラスパスに載っていなかった

旧 `build.gradle` は `implementation 'org.lwjgl:lwjgl-vulkan:3.3.3'` としていたが、**ModDevGradle は実行時クラスパス (`clientLegacyClasspath.txt`) を `additionalRuntimeClasspath` から構築する**ため、`lwjgl-vulkan` / `lwjgl-shaderc` はどちらもゲームのクラスパスに載っていなかった。

つまり旧コードは仮に呼び出されていたとしても、最初の Vulkan クラス参照で `NoClassDefFoundError` になっていた。§2 の「一度も実行されていない」という判定を裏付ける独立した証拠である。

---

## 8. 移行手順

1. 本レポートをコミットする（既存コードの評価を履歴に残す）
2. 既存 `com.novacraft` ツリーを削除（`dcf2a5c` に残るため復元可能）
3. `mod_id` / パッケージを `novacraftshader` へ変更し、client-only 最小構成で起動確認
4. 上記「移植する資産」を新パッケージへ移し、計画書 §5 の `VulkanPlatform` から積み上げる
