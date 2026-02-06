# McCreateShader

Minecraft Forge mod for shader creation.

- Minecraft: 1.20.1
- Forge: 47.3.0
- Gradle: 8.1.1
- Java: 17

## 前提条件

- JDK 17

## ビルド

```bash
./gradlew build
```

成果物は `build/libs/mccreateshader-1.0.0.jar` に生成されます。

## 開発環境のセットアップ

### IntelliJ IDEA

```bash
./gradlew genIntellijRuns
```

プロジェクトをIntelliJで開き、生成されたRun Configurationを使用してください。

### Eclipse

```bash
./gradlew genEclipseRuns
```

### VS Code

```bash
./gradlew genVSCodeRuns
```

## クライアント起動（開発用）

```bash
./gradlew runClient
```

## サーバー起動（開発用）

```bash
./gradlew runServer
```

## Modの導入

1. `./gradlew build` を実行
2. `build/libs/mccreateshader-1.0.0.jar` を Minecraft の `mods/` フォルダにコピー
