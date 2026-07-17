# oh-my-erii-plugins

Erii 的社区插件集合。这个仓库是独立的 Gradle 多项目工程，每个子目录对应一个 PF4J 插件，构建产物可以直接放入 Erii 的 `plugins/` 目录使用。

## 插件列表

| 插件             | 目录                | 简介                           |
|----------------|-------------------|------------------------------|
| animal         | `animal/`         | 虚拟宠物养成插件                     |
| chat           | `chat/`           | `/chat` 命令，带短期记忆的群聊对话        |
| chat-heatmap   | `chat-heatmap/`   | 聊天热力图和发言统计                   |
| lolisuki       | `lolisuki/`       | 二次元图片请求路由插件                  |
| magenet-pics   | `magenet-pics/`   | Magnet 图片预览插件                |
| net-ease-music | `net-ease-music/` | 网易云音乐搜索和点播                   |
| qq-face        | `qq-face/`        | 基于向量匹配的 QQ 表情发送工具            |
| random-api     | `random-api/`     | 将 HTTP API 配置为斜杠命令，支持文本和图片响应 |
| rollpig        | `rollpig/`        | 抽小猪小游戏插件                     |

部分插件目录内有更详细的 `README.md`，配置项和使用方式以插件自己的说明为准。

## 环境要求

- JDK 17+
- Gradle Wrapper（仓库内已包含 `gradlew` / `gradlew.bat`）
- 本地可解析 `uesugi.erii-plugin` Gradle 插件

如果构建时报 `uesugi.erii-plugin` 找不到，需要先在 Erii 主仓库中构建并发布 `erii-plugin-gradle` 到 `mavenLocal()`。

## 构建

在本目录执行：

```bash
# Linux / macOS
./gradlew build

# Windows
.\gradlew.bat build
```

构建所有插件并汇总产物：

```bash
# 产物按插件分目录输出到 build/plugins/<plugin-id>/
./gradlew assembleAllPlugins

# 产物直接输出到 build/plugins/
./gradlew buildAllPlugins
```

单独构建某个插件：

```bash
./gradlew :rollpig:pluginZip
./gradlew :animal:pluginZip
```

插件 ZIP 生成后，将对应 `.zip` 复制到 Erii 运行目录的 `plugins/` 下，然后重启 Erii。

## npm 分发包

`distribution/` 目录维护了面向 npm 分发的插件包：

```bash
cd distribution
npm install
```

当前 `distribution/package.json` 中包含：

- `animal`
- `chat`
- `chat-heatmap`
- `lolisuki`
- `net-ease-music`
- `qq-face`
- `rollpig`

`magenet-pics` 和 `random-api` 目前是 Gradle 子项目，但还没有加入 `distribution` workspace。

## 开发新插件

1. 在 `settings.gradle.kts` 中 `include("<plugin-id>")`。
2. 新建插件子项目，并应用 `uesugi.erii-plugin`。
3. 在主 Kotlin 文件中声明 `@file:Definition(...)` 或 `@PluginDefinition(...)`。
4. 使用 SPI 注解注册能力，例如 `@Cmd`、`@Route`、`@LLMTool`、`@ChatMessage`。
5. 如需配置，放在 `src/main/resources/schema.json` 或插件资源文件中。
6. 运行 `./gradlew :<plugin-id>:pluginZip` 验证 ZIP 产物。

## 许可证

MIT，见 [LICENSE](LICENSE)。
