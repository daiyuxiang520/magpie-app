# 第三方组件与许可声明

本文档说明 magpie Android（`com.usemagpie.app`）随 APK 分发或构建时依赖的第三方组件及其许可信息。本项目自身以 MIT 许可发布，完整文本见 [LICENSE](LICENSE)。

## 1. 上游项目

### yetone/magpie

- 项目：`yetone/magpie`（统一订阅式 AI 网关，Go 语言编写）
- 许可：MIT License
- 项目热度：GitHub 约 47k stars（截至本文档编写时）
- 与本项目的关系：本仓库是 magpie 的 Android 原生外壳，不包含也不修改上游 Go 源码；网关能力由上游编译的二进制提供。

### yetone/magpie-releases

- 项目：`yetone/magpie-releases`（上游官方发布仓库）
- 许可：MIT License
- 与本项目的关系：提供 magpie 的预编译发布产物，包括 `magpie-cli-android-arm64` 等资源。

## 2. 随 APK 分发的二进制

| 文件 | 来源 | 许可与版权 |
| --- | --- | --- |
| `app/src/main/jniLibs/arm64-v8a/libmagpie.so` | 来自 `yetone/magpie-releases` 的 `android-arm64` 网关二进制；重命名为 jniLib 名称以满足 Android 打包与执行要求 | MIT License，版权归 `yetone/magpie` 项目作者 |
| `app/src/main/jniLibs/arm64-v8a/libmagpiebun.so` | 来自 `yetone/magpie-releases` 发布物的 Bun 运行时，作为 magpie 的插件运行时随包提供 | MIT License，版权归 Oven |

说明：Android 10 及以上版本禁止执行应用数据目录中的文件，而上游自动下载的 Bun 会被系统拒绝执行。因此本项目将 Bun 作为 native library 打包，并通过 `MAGPIE_BUN` 环境变量指向 `nativeLibraryDir` 中的 `libmagpiebun.so`。

## 3. 构建与运行依赖

| 组件 | 提供方 | 许可 |
| --- | --- | --- |
| Kotlin 标准库、kotlinx.coroutines、kotlinx.serialization | JetBrains | Apache License 2.0 |
| AndroidX Core、Lifecycle、Activity Compose、Navigation Compose、DataStore、WebKit | Google | Apache License 2.0 |
| Jetpack Compose（UI、Material 3、Material Icons Extended） | Google | Apache License 2.0 |
| Android Gradle Plugin | Google | Apache License 2.0 |
| Kotlin Gradle Plugin | JetBrains | Apache License 2.0 |

## 4. 许可说明与再分发

- 上述 MIT 组件的完整许可文本随各自上游项目提供；再分发本 APK 或其中二进制时，请保留相应的版权声明与许可声明。
- Apache License 2.0 组件的许可文本见 AndroidX 与 Jetpack 的官方发布物。
- `libmagpie.so` 与 `libmagpiebun.so` 的版权归各自权利人所有；本仓库仅以预编译二进制形式分发，不包含上游源码。
