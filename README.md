# NovaCraftShader

NeoForge 向けの Vulkan / MoltenVK API MOD。

Windows・Linux では Native Vulkan、macOS では MoltenVK 経由で Metal を使う。Minecraft の OpenGL 描画には手を触れず、独立した Vulkan コンテキストを他の MOD へ提供する。Vulkan が使えない環境では機能縮退するだけで、ゲームの起動を妨げない。

- Minecraft: 1.21.1
- NeoForge: 21.1.77
- Java: 21
- LWJGL: 3.3.3
- 対象: クライアントのみ

旧 Forge 実装の評価は [`INVENTORY.md`](INVENTORY.md)、他の MOD 向けの手引きは [`docs/compute-api.md`](docs/compute-api.md) を参照。フェーズ構成は Vulkan / MoltenVK API MOD 開発計画書（リポジトリ外）に従う。

`docs/legacy/` にあるのは削除した旧 NovaCraft Renderer（Forge 1.20.1）の資料で、現行のものではない。

## 現在の到達点

Phase 0（調査・骨格・再現環境）、Phase 1（Vulkan Compute MVP）、Phase 2（公開 Compute API と堅牢化）が完了。Phase 3（Graphics 基盤）はオフスクリーン描画と swapchain まで到達。Phase 4（Minecraft 統合）は Vulkan→OpenGL ブリッジのみ着手。

**Phase 0**

- `VulkanPlatform` 抽象と Native / MoltenVK 実装。OS 名分岐ではなく、実際に列挙した extension / layer / feature で判断する
- Instance / PhysicalDevice の列挙と `capabilities.json` 出力
- Validation debug messenger と JSON Lines 形式の構造化ログ
- localhost 限定の TestController と CLI クライアント
- 決定的テストシーンと画像比較、テスト artifact と manifest の出力

**Phase 1**

- `LogicalDevice` — 選択したデバイスから queue family を解決し、サポートを確認した feature だけを有効化する
- `DeviceMemory` — 用途別のメモリタイプ選択、割り当て追跡、終了時のリーク報告
- `GpuBuffer` — non-coherent メモリの flush / invalidate を含むホストアクセス
- `CommandPool` — `vkQueueWaitIdle` ではなく timeout 付き fence で待つ
- `ShaderCompiler` — shaderc インスタンスを再利用し、ターゲット環境を含むキーでキャッシュ
- `ComputePipeline` — バインディング数を呼び出し側が指定する descriptor set + push constants
- `ComputeSelfTest` — saxpy を 1,048,576 要素で実行し CPU リファレンスと比較

Apple Silicon / MoltenVK 1.2.261 での実測: 全要素一致、最大相対誤差 5.96e-08（float 1 ULP、FMA 由来）、メモリリーク 0、初回 113ms・キャッシュ後 6ms。Compute 実行の前後で全シーンの描画が変わらないことも確認済み。

```bash
tools/testctl.py compute-selftest --pretty
```

**Phase 2**

- `com.novacraftshader.api` — 他の MOD が使う公開 Compute API。`NovaCraftShaderCompute.support()` で可否を値として問い合わせ、`open()` でセッションを開く。Vulkan が無いことは例外ではなく通常の答え
- `SpirvReflection` — コンパイル済み SPIR-V から binding 契約を読み出し、Java 側の宣言と突き合わせる
- セッション単位のリソース所有。allocator と command pool をセッションごとに持つため、リークは「誰の」リークか分かる
- `dispatchAsync()` / `ComputeTask` — 非同期 submit と `CompletableFuture`。描画スレッドを止めずに GPU へ投げられる
- `PipelineCache` — `VkPipelineCache` をディスクへ永続化。デバイス不一致は header で弾く
- `StressCheck` — 24 セッション周回 + 4 並行セッション + 非同期8本 + ping-pong 64パス、計160ディスパッチを毎回検証（リーク・競合・ハング）
- device lost の診断 — 一度失われたデバイスは記録され、以降の呼び出しが即座に同じ理由で失敗する
- サンプル MOD（`src/sample`）— API jar のみに依存する別 MOD。開発者ドキュメントは [`docs/compute-api.md`](docs/compute-api.md)

計画書 Phase 2 の完了条件はすべて満たした。転送のバッチ化は計画書では Phase 6（最適化）の項目なので、そちらへ送る。

**Phase 3（Graphics 基盤・実験機能）**

- `GpuImage` — 画像・メモリ・ビューとレイアウト追跡。深度フォーマットはデバイスに問い合わせて選ぶ
- `RenderTarget` — dynamic rendering と従来 render pass の**両経路**。capability で選択し、`-Dnovacraftshader.graphics.forceRenderPass=true` で切り替えて両方を検証できる
- `GraphicsPipeline` — 頂点入力・深度テスト・固定ビューポート
- `Swapchain` — present 対応の確認、画像ごとの render-finished セマフォ、`oldSwapchain` を渡す再生成
- `TestScene` / `SceneRenderer` — 深度で重なる 3 つの矩形を平坦シェーディングで描画し、6 点のピクセル値を厳密に検査

| 検証項目 | 状態 |
|---|---|
| 固定テストシーンの描画 | macOS / Linux で合格。**両実装でピクセル完全一致** |
| dynamic rendering と render pass の一致 | 両経路が同一画像を生成 |
| swapchain・acquire・present・**リサイズ再生成** | Linux で 12 フレーム present、validation エラー 0 |
| validation log | 両環境で 0 件 |
| Windows での描画 | **未検証**（仮想 GPU に Vulkan ドライバが無い） |
| 画面への実表示・フルスクリーン切替 | swapchain 経由は**未実装**。ウィンドウが要る（下記ブリッジで代替中） |

**Phase 4（Minecraft 統合）— ごく初期**

Minecraft のウィンドウは OpenGL コンテキスト付きで作られるため、Vulkan の swapchain を載せられない。そこで計画書 §9.2 が最初に指示する経路、**ホストメモリ経由のコピー**でブリッジを作った。Vulkan がオフスクリーンに描き、CPU へ読み戻し、Minecraft のテクスチャとしてアップロードして画面に重ねる。

```bash
tools/testctl.py set-renderer --arg renderer=vulkan   # Vulkan の描画結果を画面に出す
tools/testctl.py set-renderer --arg renderer=opengl   # 隠す
```

実測（ワールド内でキャプチャしたスクリーンショットのピクセル計数）:

| | 純赤 | 純緑 | 純青 | シーン背景 |
|---|---|---|---|---|
| ブリッジ ON | 344,064 px | 208,896 px | 252,960 px | 144,352 px |
| ブリッジ OFF | 0 | 0 | 0 | 0 |

Minecraft の描画がこれらの色を正確に出すことはないので、Vulkan のピクセルが往復を無傷で通ったことの証拠になる。

**これはレンダラの置き換えではない。** Minecraft は従来どおり OpenGL で自分を描いており、その上に Vulkan の画を重ねているだけ。地形・エンティティ・パーティクル・GUI を Vulkan で描く実装は未着手。Sodium については互換マトリクス、Minecraft 描画経路については地形パスを奪える継ぎ目まで到達しているが、どちらも既定では一切作用しない（下記）。

### ゼロコピーは macOS では不可能

`tools/testctl.py dump-interop` で両側の能力を実測できる。この開発機での結果:

```
GL: 4.1 Metal - 90.5
GL_EXT_memory_object      : false     ← OpenGL 側に取り込む手段が無い
GL_EXT_semaphore          : false
Vulkan external memory    : true
Vulkan handle types       : [VK_EXT_metal_objects]
ゼロコピー可能            : false
```

Vulkan 側はメモリを書き出せるが、**Apple の OpenGL は 4.1 で凍結されており `GL_EXT_memory_object` を持たない**。共有の片側が存在しないため、macOS ではホストメモリ経由のコピーが唯一の経路になる。Linux / Windows の実ドライバなら成立しうるが、この環境では検証できない（Linux VM に GL 無し、Windows VM に Vulkan ドライバ無し）。

### ブリッジの実測費用

定常状態（初回のシェーダーコンパイルを除く）:

| 解像度 | render+readback | convert | upload | 合計 |
|---|---|---|---|---|
| 256×256 | 2ms | 0ms | 0ms | **2ms** |
| 1280×720 | 3ms | 0ms | 0ms | **3ms** |
| 1920×1080 | 5ms | 1ms | 1ms | **7ms** |
| 2560×1440 | 12ms | 2ms | 3ms | **17ms** |

初回のみ 45ms（シェーダーコンパイルとパイプライン生成）。2回目以降は pipeline cache が効く。

2560×1440 の 17ms は 60fps の予算 16.7ms を超える。**このブリッジは毎フレーム全画面を運ぶ用途には使えない**。部分更新や低頻度の用途なら成立する。

`docs/legacy/` にあるのは削除した旧 NovaCraft Renderer（Forge 1.20.1）の資料で、現行のものではない。

## Minecraft 描画経路への介入

計画書 §9.1 は「MOD の存在だけで renderer mixin を強制適用しない」ことを求めている。この要件を満たすため、**mixin config plugin の段階で適用可否を決めている**。

```java
public boolean shouldApplyMixin(String target, String mixin) {
    return enabled;   // -Dnovacraftshader.render.intercept が無ければ false
}
```

適用してから中で if で分岐する方式では要件を満たさない。その時点で `LevelRenderer` は既に書き換わっており、injection point が bytecode に残り、クラスのハッシュも変わる。plugin で拒否すれば、クラスは Minecraft が出荷したそのままロードされる。代償として切り替えは起動時限定になるが、既定側が安全である方を優先した。

```bash
./gradlew runClient                          # 既定: mixin は適用されない
./gradlew runClient -Prender_intercept=true  # 適用する
```

```
$ python3 tools/testctl.py dump-renderpath
The render mixins were not applied. Minecraft is drawing with the bytecode it
shipped; start with -Dnovacraftshader.render.intercept=true to change that.
```

### 継ぎ目は `LevelRenderer.renderSectionLayer`

1 フレームにつき地形パス 1 回、各呼び出しがそのパスの可視チャンクセクションを全て描く。まとまった量の geometry を一度に奪える最も細い場所。実測で 5 パスを確認:

```
Reached 5 terrain pass(es): [solid, cutout_mipped, cutout, translucent, tripwire]
{ "solid": 497, "cutout_mipped": 497, "cutout": 497, "translucent": 497, "tripwire": 497 }
```

継ぎ目が本物であることは **奪って消えるか**で確認する。Vulkan 側はまだ何も描かないので、奪ったパスの geometry はそのまま消える:

```bash
python3 tools/testctl.py suppress-pass --arg pass=solid    # 一つ奪う
python3 tools/testctl.py suppress-pass                     # 全て返す
```

5 パス全てを奪うと画面から地形が完全に消える（差分 100%、MAE 141）。injection しただけの位置ではなく、実際に所有権を取れる位置であることの確認。

### ベンチマークと Metal 移行の見込み

`benchmark` コマンドが frame time を計測し JSON に残す（avg / 1% low / p50 / p95 / p99 / hitch 数）。Metal 計画の性能主張はこの数字で判定する。

```bash
python3 tools/testctl.py benchmark --arg id=my-run --arg warmupMs=5000 --arg durationMs=15000
# → run/novacraftshader/runs/<run>/benchmarks/my-run.json
```

開発機（Apple Silicon）での OpenGL 基準値。normal world・renderDistance 16・1920x1080・vsync off・起動を分けて各 3 回、中央値:

| 構成 | avg fps | ms/frame | 1% low |
|---|---:|---:|---:|
| vanilla GL | 176 | 5.67 | 80 |
| vanilla GL・地形 suppress | 808 | 1.24 | 123 |
| Sodium GL | 560 | 1.79 | 122 |
| Sodium GL・地形 suppress | 718 | 1.39 | 131 |

読み方: **vanilla はフレームの 78% を地形描画に使っている**（suppress-pass で地形パスを奪った差分）。Sodium は同一 GL 上でそれを 0.39ms にする — 地形レンダラの実装だけで 3.18 倍の差が出ることの実測。Metal/Vulkan native はこの領域を変換層（Apple GL は Metal 上のエミュレーション）なしで扱う。平均 fps に既に余裕があるこの開発機では、改善の主戦場は 1% low / p99（Sodium でも 1% low は平均の 1/4 に落ちる）。

### OpenGL 無しで画面に出す経路は動く

```bash
./gradlew presentDemo
```

`GLFW_NO_API` window に `CAMetalLayer` を attach（LWJGL の objc_msgSend binding のみ、ObjC++ 不要）、`VK_EXT_metal_surface` で surface を作り、既存の Swapchain が MoltenVK 経由で present する。完全直列ループで 118fps（120Hz display sync 上限、p50 8.36ms）。**「Minecraft の window は OpenGL でなければならない」は成立しない**ことの実証で、17ms/frame の CPU ブリッジに代わる出口がこれになる。

実装で踏んだ罠 2 つ（native bridge を書く時も同じ）: ObjC の autoreleased 戻り値（`+layer` 等）は autorelease pool の無い JVM スレッドでは次の message までに死ぬ — `alloc`/`init` を使う。`VkMetalSurfaceCreateInfoEXT.pLayer` には layer ポインタ値を struct へ直接書く — LWJGL の PointerBuffer setter 経由だとバッファのアドレスが入り、MoltenVK がバッファを layer と誤読して abort する。

## Sodium が入っていても同じ継ぎ目が効く

Sodium 0.8.12 は `renderSectionLayer` を置き換えるのではなく内側に入るため、HEAD への injection はその上流にある。Sodium 有無どちらでも 5 パスに到達し、どちらでも全パスを奪うと地形が 100% 消える。

つまり **地形パス単位の奪取は version adapter を必要としない**。アダプタが要るのはその先——chunk build、buffer upload、visibility といった Sodium internals に触る段階。

### 適用しても描画は変わらない

`-Prender_intercept=true` で起動し、何も奪わずに全シーンを撮って既定起動と比較した結果は **6/6 PASS**（terrain-opaque と sky は差分 0 ピクセル）。観測のためだけに入った mixin が絵を動かしていないことの確認。

## Sodium

計画書 §9.1 は「MOD の存在だけで renderer mixin を強制適用しない」ことを、§9.3 は「Sodium internals への patch 範囲を version adapter に閉じ込め、version ごとに互換マトリクスを管理する」ことを求めている。現状はそのマトリクスまでで、**patch は一切行っていない**。Sodium は入っていても入っていなくても、これまで通り地形を描く。

```bash
python3 tools/testctl.py dump-sodium --pretty
```

```
Sodium 0.8.12+mc1.21.1 matches Sodium 0.7.x - 0.8.x; all 4 anchors hold.
Nothing is patched -- Sodium is drawing the world as it always does.
```

### アンカー方式

version 番号だけでは何も保証されない。Sodium は internals を公開 API としていないため、同じ 1.21.1 向けでも名前とシグネチャが動く。実測した例:

| 統合点 | 0.6.13 | 0.8.12 |
|---|---|---|
| chunk build | `ChunkBuildBuffers.createMesh(TerrainRenderPass, boolean)` | `(TerrainRenderPass, int, boolean, boolean)` |
| buffer upload | `StagingBuffer.enqueueCopy(CommandList, ByteBuffer, GlBuffer, long)` | 同一 |
| visibility | `OcclusionCuller.findVisible(OcclusionCuller$Visitor, ...)` | `findVisible(lists.RenderSectionVisitor, ...)` |
| draw submission | `ChunkRenderer.render(..., CameraTransform)` | `render(..., CameraTransform, boolean)` |

4 つのうち 3 つが変わっている。そこで各アダプタは、依存する内部メンバを **アンカー** として宣言し、起動時に実際のクラスへ照合する。1 つでも外れれば `DEGRADED` を返して統合を拒否し、どのメンバが動いたかを名指しする。「0.7 に対応」と表に書くことと、それが今そのマシンで成立していることを分けるための仕組み。

### 開発用の Sodium

`gradle.properties` の `with_sodium` / `sodium_version` で制御する。プレイヤーと同じく `run/mods/` に jar を置く方式で、Gradle 依存にはしていない（compile 時に link すると単一 version に固定され、「Sodium 不在」が表現できなくなる）。

```bash
./gradlew runClient                        # Sodium あり
./gradlew runClient -Pwith_sodium=false    # Sodium なし
```

### Sodium は描画結果を変える

同一マシン・同一ビルドで全シーンを撮り比べた結果、Sodium の有無で **5/6 のシーンが一致しない**（MAE 0.24〜0.54、foliage の最大チャネル差 250）。これは Sodium が正しく動いている証拠であってバグではないが、**ゴールデン画像は Sodium の状態ごとに別物**ということでもある。

そのため manifest.json が Sodium の version を記録し、`compare.py` は状態の違う run 同士の比較を拒否する:

```
error: these runs used different terrain renderers -- baseline has Sodium absent,
the run under test has Sodium 0.8.12+mc1.21.1.
```

### Sodium 下では再現性が落ちる

2 回起動して同じシーンを撮った差分（同一マシン・同一ビルド）:

| シーン | Sodium なし | Sodium あり |
|---|---|---|
| sky | 0 px | 0 px |
| terrain-opaque | 0 px | 0 px（ただし最大チャネル差 1 の揺らぎが残る） |
| hud | 0 px | 0 px（同上） |
| entities | 58 px | 369 px |
| cutout-foliage | 126 px | 499 px |
| water-translucent | 22,613 px (0.6%) | 146,105 px (4.0%), MAE 0.28 |

water の差が突出しているのは、Sodium が translucent geometry のソートを worker thread で行うため、water quad のブレンド順が起動ごとに固定されないから。

`thresholds.json` の各シーンは `withSodium` ブロックを持ち、run が Sodium ありと記録している場合だけそちらが使われる。vanilla 側の閾値は締めたまま——本 MOD の regression が現れるのはそちら。両経路とも 6/6 PASS を確認済み。

## 他の MOD から使う

完全な手引きは [`docs/compute-api.md`](docs/compute-api.md)、動く実例は [`src/sample`](src/sample) にある。

```java
ComputeSupport support = NovaCraftShaderCompute.support();
if (!support.isUsable()) {
    LOGGER.info("Compute unavailable: {}", support.detail());
    return;   // Vulkan が無いのは異常ではない
}

try (ComputeSession session = NovaCraftShaderCompute.open("mymod")) {
    ComputeProgram program = session.compile(glslSource, "blur", 2, 8);
    try (ComputeBuffer in = session.createFloatBuffer(count);
         ComputeBuffer out = session.createFloatBuffer(count)) {
        in.write(values);
        session.dispatch(program, List.of(in, out), pushConstants,
                         program.workgroupsFor(count));
        out.read(results);
    }
}
```

`compile()` は宣言した binding 数・push constant サイズを**コンパイル済みシェーダーと突き合わせて**、食い違えば拒否する。両者は手で二度書かれる情報で、ずれても実行時には黙って動き、descriptor が書かれないまま 0 が読めるだけになる（実際にそれで一日溶かした）。

`workgroupsFor()` はシェーダーの `local_size_x` をリフレクションで読んで必要な workgroup 数を計算する。ディスパッチ側とシェーダー側で数を二重管理しなくて済む。

描画スレッドから使う場合は非同期版を使う。

```java
ComputeTask task = session.dispatchAsync(program, List.of(in, out), pc, groups);
// ... フレームの続きを処理 ...
if (task.isComplete()) {
    out.read(results);
    task.close();          // GPU 完了を待ってコマンドバッファを解放
}
```

`ComputeTask` はバインドしたバッファを保持する。完了前にバッファを close しようとすると `ComputeException` になる。descriptor set がまだ指しているバッファを破棄するのはメモリ破壊であって、失敗として報告されないため。

### Phase 2 で validation が捕まえたもの

非同期対応を入れた直後、Linux の validation が macOS では出なかった問題を2件指摘した。どちらも「動いているように見える」種類のもの。

| 指摘 | 実体 |
|---|---|
| `VUID-vkDestroyBuffer-buffer-00922` | ディスパッチ実行中のバッファを破棄していた。API 側で使用中カウントを持ち、close を拒否するようにした |
| （同じ調査で判明） | pipeline あたり descriptor set が1個しかなく、重複ディスパッチが互いのバインドを上書きしていた。1ディスパッチ1セットのプール方式に変更 |

後者は validation の直接の指摘ではなく前者を追う過程で見つかったが、放置すれば並行実行時に「もっともらしい間違った数値」を返し続ける設計欠陥だった。

### API 境界はビルドが強制する

サンプル MOD のコンパイルクラスパスは `apiJar`（`api` と `capability` の10クラスのみ）と NeoForge だけ。内部クラスに触れるとビルドが落ちる。

```
$ # サンプルに import com.novacraftshader.core.VulkanContext; を追加
エラー: パッケージcom.novacraftshader.coreは存在しません
```

「公開 API だけで足りる」がコメントの主張ではなく、ビルドで検査される事実になっている。

## ビルド

```bash
./gradlew build
```

成果物は `build/libs/novacraftshader-0.1.0.jar`。

## クライアント起動（開発用）

```bash
./gradlew runClient
```

起動すると Vulkan を検査し、結果を `run/novacraftshader/runs/<run-id>/capabilities.json` へ書き出してゲームログに要約を出す。

## 自動テスト

開発実行では TestController が localhost に立ち上がる。起動ごとに生成したトークンとポートを `run/novacraftshader/testcontroller.json` に書くので、CLI クライアントはそれを読んで接続する。リリース版の jar には起動フラグが渡らないため、この機構は動かない。

```bash
# 別ターミナルでゲームを起動しておく
./gradlew runClient &

# 単発コマンド
tools/testctl.py wait-ready
tools/testctl.py capture --arg id=title-screen
tools/testctl.py dump-capabilities --pretty

# シーンスクリプト。最初の失敗で止まり、終了コードで結果を返す
tools/testctl.py --script tools/scenes/smoke.txt
```

利用可能なコマンドは `tools/testctl.py help --pretty` で確認できる。`set-renderer` と `set-shaderpack` は該当フェーズが未着手のため `UNSUPPORTED` を返す（成功を装わない）。

### 決定的テストシーン

ワールドのセーブデータはコミットしない。**シードと構築コマンドの列そのものがワールドの定義**であり、初回実行時に生成される。同じ Minecraft バージョンなら誰の環境でも同じ地形が再現され、リージョンファイルを git に入れずに済む。

```bash
# 一度だけ: ワールドを生成して構築
tools/testctl.py --script tools/scenes/testworld.txt

# 毎回: 全シーンを撮影
tools/testctl.py --script tools/scenes/capture-all.txt

# 2つの run を比較（決定性の検証、およびリグレッション判定）
tools/compare.py --baseline <run A> --actual <run B> --exact \
                 --thresholds tools/scenes/thresholds.json
```

シーンは原点を中心に方角ごとに配置してあり、`camera` の yaw だけで切り替わる。南＝不透明地形、北＝水、東＝カットアウト（ガラス・葉）、西＝エンティティ。

`tools/compare.py` は標準ライブラリのみで PNG のデコード・エンコードを行う。CI ランナーに Pillow や numpy を用意させないための設計。MAE・RMSE・最大チャンネル差・差分ピクセル率の4指標で判定し、`diff.png` と `metrics.json` を出力する。

### 非決定性への対処

固定フレーム数の待機では不十分だと実測で判明している。以下は実際に踏んだ問題と対策。

| 症状 | 原因 | 対策 |
|---|---|---|
| 同じシーンが run 間で画面の 79% 変わる | `Gui.vignetteBrightness` は毎フレーム残差の 1% しか進まず、数百フレームでも収束しない | `wait-stable`（既定 tolerance=0）でフレーム間が完全一致するまで待つ |
| 全シーンが 100% 変わる | ウィンドウがフォーカスを失うと自動ポーズし、ポーズメニュー越しに撮影される | `stay-focused` で `pauseOnLostFocus=false`。`capture` は画面が開いていると既定で失敗する |
| チャンクに穴が空く | フレームは描画されるがセクションのメッシュ生成が未完了 | `wait-chunks` でキューが空になるまで待つ |
| 水面付近だけ差分が出る | 水テクスチャは 32 フレームの循環アニメーションでクライアント側では止められない | `thresholds.json` で該当シーンに実測値ベースの許容値を与える |

`wait-stable` は収束しなかった場合、残差を数値で返す。「このシーンはアニメーションしている」という診断がそのまま閾値の根拠になる。

### artifact の構造

```text
run/novacraftshader/
├── testcontroller.json          ハンドシェイク。終了時に削除される
├── latest-run.txt               直近の run-id
└── runs/<run-id>/
    ├── manifest.json            git commit・環境・GPU・シーン一覧
    ├── capabilities.json        Vulkan の全数値
    ├── environment.json
    ├── logs/validation.jsonl
    └── scenes/<scene-id>/actual.png
```

CI から収集する場合は `-Dnovacraftshader.artifacts=<path>` で出力先を差し替えられる。

## 開発用システムプロパティ

| プロパティ | 既定 | 用途 |
|---|---|---|
| `novacraftshader.dev` | 開発実行のみ true | 以下すべての前提。リリース版では常に false |
| `novacraftshader.vulkan.validation` | 開発実行で true | Validation Layers の要求。実際に有効になるかは環境次第 |
| `novacraftshader.testcontroller` | 未設定（有効・ポート自動） | `off` で無効化。数値でポート固定 |
| `novacraftshader.artifacts` | `<gameDir>/novacraftshader` | artifact の出力先 |
| `novacraftshader.forceUnavailable` | false | Vulkan 無しを再現し縮退経路を試す |
| `novacraftshader.graphics.forceRenderPass` | false | dynamic rendering 対応機で従来 render pass 経路を試す |
| `novacraftshader.gitCommit` | build.gradle が設定 | manifest に記録する commit |

## ヘッドレス実行（Minecraft 無しでの検証）

Vulkan 層は Minecraft に依存しない。`platform` / `capability` / `core` / `compute` / `diagnostics` は素の JVM で動くので、ゲームもウィンドウも GPU も無い環境で検証できる。

```bash
./gradlew headlessDist          # build/headless を生成（約24MB、全プラットフォームのnatives入り）
build/headless/headless-run.sh  # ここで実行
```

`build/headless` を丸ごと別マシンへコピーすればそこで動く。JDK 21 が必要（`JAVA_HOME` で指定可）。Windows は `headless-run.cmd`。

終了コード: 0 = 全合格 / 2 = デバイス無し / 3 = compute 不一致 / 4 = メモリリーク / 5 = validation エラー / 6 = 契約チェック不良 / 7 = 公開 API 不良 / 8 = ストレス失敗 / 9 = 描画失敗 / 10 = swapchain 失敗。

**これが存在する理由は Validation Layers。** layer は Vulkan loader が提供するもので、macOS には loader が無く MoltenVK が ICD として直接ロードされるため、**開発機では validation を一切動かせない**。実際、descriptor 書き込みの `descriptorCount` が 0 のまま無言で動くバグを macOS では検出できなかった。loader のあるマシン（software 実装の Mesa lavapipe でも可）へ持って行けば、同じコードを layer 監視下で走らせられる。

### 実測（3プラットフォーム）

| 環境 | Vulkan | validation | compute self-test | 終了 |
|---|---|---|---|---|
| macOS / Apple Silicon | MoltenVK 1.2.261 | 利用不可（layer無し） | 一致、最大相対誤差 5.96e-08 | 0 |
| Linux arm64 VM | Mesa lavapipe 1.4.318 (CPU) | **有効** | 一致、最大相対誤差 1.19e-07 | 0 |
| Windows arm64 VM | ドライバ無し | 利用不可 | 未実行 | 2 |

Windows の 2 は想定どおりの結果。仮想 GPU は Vulkan を出さないため。`vkCreateInstance` が `VK_ERROR_INCOMPATIBLE_DRIVER` を返し、クラッシュせず理由を報告して縮退する経路の実証になっている。

同じ shader が MoltenVK と lavapipe で許容誤差内に収まったことで、計画書 Phase 1 の完了条件「Native Vulkan と MoltenVK で同一 Compute shader が通る／数値結果が許容誤差内で一致する」を実機で満たした。

### CI

`.github/workflows/headless.yml` が push ごとに3 OS で走る。判定は `tools/ci_headless_check.py` に集約してあり、ローカルでも同じものを実行できる。

| ジョブ | Vulkan | ポリシー |
|---|---|---|
| ubuntu-latest | lavapipe を apt で導入 | デバイス必須 + **validation 必須** |
| macos-latest | MoltenVK（LWJGL 同梱） | デバイス必須 |
| windows-latest | ドライバ無し | 縮退（デバイス無しを許容） |

加えて全 OS で `-Dnovacraftshader.forceUnavailable=true` を付けた縮退チェックを走らせる。「Vulkan が無くても壊れない」は要件だが、放っておくとドライバの無いマシンでしか検証されない。

### ローカル VM での検証

Validation Layers は Vulkan loader が提供するもので、macOS には loader が無い。開発機で validation を回すには、loader のある OS を仮想マシンで用意する。**GPU 加速は不要** — Mesa lavapipe（CPU 実装）で十分で、compute の正しさ検証に GPU は要らない。

Linux ゲスト側に必要なもの:

```bash
sudo apt-get install -y openjdk-21-jdk-headless vulkan-validationlayers mesa-vulkan-drivers
```

`build/headless` をゲストへ転送し、`tools/ci_headless_check.py --require-validation` を実行する。転送手段は環境次第（共有フォルダ、SSH、ホストの一時 HTTP サーバなど）。

同じことを CI が `ubuntu-latest` で自動的に行うので、日常的には push すれば足りる。手元 VM は CI へ出す前の確認用。

## macOS について

macOS には Vulkan loader が標準搭載されていないが、LWJGL の `lwjgl-vulkan` natives 成果物が `libMoltenVK.dylib` 本体を含んでおり、`VK.create()` がこれを bundled library としてロードする。**LunarG Vulkan SDK のインストールは不要。**

その代わり MoltenVK は loader を介さず ICD として直接ロードされるため、次の制約がある。

- **Validation Layers が使えない。** layer は loader の機能であり、列挙される layer は `MoltenVK` のみ。`VK_LAYER_KHRONOS_validation` は存在しない
- **`VK_KHR_portability_enumeration` が存在しない。** これも loader の機能なので、`VkInstanceCreateInfo.flags` は `0x0` が正しい
- `VK_EXT_debug_utils` は存在するため、debug messenger 自体は生成できる

LunarG SDK をインストールした環境では LWJGL が `libvulkan.1.dylib` へフォールバックし、layer と portability enumeration が通常どおり使えるようになる。どちらの構成かは `capabilities.json` の `platform.libraries.resolvedLibrary` に記録される。

Validation を伴うテストは Windows / Linux を主戦場とし、macOS では縮退させる。
