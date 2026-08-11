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

Phase 0（調査・骨格・再現環境）、Phase 1（Vulkan Compute MVP）、Phase 2（公開 Compute API と堅牢化）が完了している。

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

Graphics（Phase 3 以降）は未着手。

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
| `novacraftshader.gitCommit` | build.gradle が設定 | manifest に記録する commit |

## ヘッドレス実行（Minecraft 無しでの検証）

Vulkan 層は Minecraft に依存しない。`platform` / `capability` / `core` / `compute` / `diagnostics` は素の JVM で動くので、ゲームもウィンドウも GPU も無い環境で検証できる。

```bash
./gradlew headlessDist          # build/headless を生成（約24MB、全プラットフォームのnatives入り）
build/headless/headless-run.sh  # ここで実行
```

`build/headless` を丸ごと別マシンへコピーすればそこで動く。JDK 21 が必要（`JAVA_HOME` で指定可）。Windows は `headless-run.cmd`。

終了コード: 0 = 全合格 / 2 = デバイス無し / 3 = compute 不一致 / 4 = メモリリーク / 5 = validation エラー。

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
