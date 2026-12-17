# magpie Android

magpie 的 Android 原生外壳应用：把上游用 Go 编写的统一订阅式 AI 网关（`yetone/magpie`）打包进 APK，在本机以后台进程方式常驻运行，并提供一套原生控制台来管理网关、供应商、用量与更新。

- 技术栈：Kotlin + Jetpack Compose + Material 3 + MVVM
- 包名：`com.usemagpie.app`
- 最低系统：Android 7.0（API 24）
- 目标 SDK：Android 14（API 34）
- ABI：仅 `arm64-v8a`

## 这是什么

magpie 是一个把多家 AI 供应商统一到一个订阅式 API 里的网关。本项目只负责它在 Android 上的运行外壳，不实现网关逻辑本身：

1. 把官方 `android-arm64` 网关二进制作为 `libmagpie.so` 打进 APK；
2. 通过 `ProcessBuilder` 启动并托管该进程；
3. 用前台服务与多层兜底机制保证它在后台长期存活；
4. 用原生 Compose 界面提供日常管理能力，并内嵌 WebView 打开完整面板。

## 功能

### 网关常驻

- 启动时优先使用「网关二进制单独更新」下载到应用私有目录的新版二进制；没有则使用 APK 内置的 `libmagpie.so`。
- 可执行时直接 `exec`；若受 SELinux 或挂载限制，则回退到系统 `linker64` 加载。
- 以应用私有目录 `files/gateway` 作为 magpie 的 `HOME`，网关的配置、密钥和用量数据都落在这里。
- 启动参数等价于 `magpie web --addr <监听地址>:<面板端口> --gateway --no-open`。
- 注入 `HOME`、`TMPDIR`、`TZ`、`MAGPIE_WEB_KEY`、`MAGPIE_ADDR`、`MAGPIE_BUN`、`DISABLE_AUTOUPDATER=1`；仅在用户显式配置过网关密钥时注入 `MAGPIE_GATEWAY_KEY`。
- 自动感知子进程退出，stdout/stderr 逐行汇入实时日志；退出后由看门狗与兜底机制拉起。

### 内置 WebView 面板

- 内置完整 magpie 面板，JavaScript、DOM Storage、Database、缩放等均可用。
- 自动携带面板访问 key 打开，底部加载进度条，支持刷新与网页级返回。
- 返回键优先让网页后退，退无可退才离开面板。

### 原生数据页

把完整面板里最常用的能力做成原生页，直接读写面板后端（`/api/...`），与 WebView 面板共用同一份数据，改完两边同步：

- **账号额度 / 用量预测 / 模型对比**：按供应商合并账号卡并去重共享额度、7 天趋势线、用量预测、P95 延迟与成功率对比。
- **网关密钥**（`GET /api/caller-keys`）：新增、删除、重命名、启用/停用、轮换密钥；新增与轮换返回的新明文只在弹窗展示一次并自动复制到剪贴板。
- **供应商**（`/api/providers`）：启用/停用（`/api/provider/{on|off}`）、连通性测试（`/api/provider/test`，按检测字段渲染）、删除（`/api/providers/delete`）；列表行可点进编辑页。刻意不做「新增供应商 / 改字段」——那需要完整表单，误改会破坏现有配置，留给完整面板。
- **路由策略**（`POST /api/providers/arrange`）：上下移动供应商调整顺序，顺序即上游尝试优先级，与面板拖拽是同一份数据。
- **插件中心**（`GET /api/plugins` + `POST /api/plugins/{op}`）：真实列出已安装插件、安装（npm 包名 / `github:owner/repo` / 本地路径）、卸载、启用/停用；首次安装会先下载 Bun（可能几分钟），轻量包已关插件宿主、装了也不生效，页内有提示。

> 另有基于 `providers.json` 与 `magpie provider` 命令的旧供应商页（见下节）；两者数据同源，原生数据页改的是面板那份。

### 供应商管理

- 直接读取 magpie 的 `providers.json` 展示供应商列表，API Key 默认脱敏显示。
- 通过下拉预设添加供应商，覆盖 DeepSeek、Kimi、智谱 GLM、MiniMax、Google Gemini、Anthropic、OpenAI、xAI、通义千问、阶跃星辰等常见厂商。
- 添加时调用 `magpie provider add <preset> -`，Key 通过 stdin 传入，不写入命令行参数；删除调用 `magpie provider rm <id>`。
- 增删操作有结果提示，删除前二次确认。

### 用量统计

- 解析 magpie 的 `usage.jsonl`，在本地聚合，不上传任何数据。
- 支持「今日 / 7 天 / 30 天」三个时间区间。
- 展示请求总数、成功/失败数、输入/输出 token 总量。
- 每日请求量柱状图；按模型（前 12 名）与按供应商的请求排行及成功/失败明细。

### 实时日志

- 网关进程的 stdout/stderr 逐行广播到日志页，保留环形缓冲便于回看。
- 自动滚动到底部，可暂停/继续，可一键清空。
- `[app]` 前缀的应用侧日志高亮为蓝色，包含 error / fail 的行高亮为红色。

### 设置

- **端口**：面板端口默认 `3430`，网关端口默认 `3425`；可修改为 `1024–65535`，两者不能相同，保存后自动重启网关生效。
- **开机自启**：默认开启，设备重启、应用更新、解锁后自动拉起。
- **局域网访问**：默认关闭；开启后监听所有网卡，同网段设备可访问面板与网关。
- **访问密钥**：面板 key 自动生成 32 位随机串，可复制、可重置；网关密钥可从 magpie 面板创建的 `caller-keys.json` 中读取并一键填入，也可手动粘贴，支持通过 `/v1/models` 测试连接。
- **后台保活**：「保活体检」一处集中显示常驻悬浮图层、忽略电池优化、精确闹钟、通知权限四项状态与一键跳转，并额外显示 ColorOS 冻结器（`cached_apps_freezer`）当前值与 App Standby 档位；另提供厂商自启动白名单入口与应用详情入口。

### App 自更新

- 从更新源的 `version.json` 检查新版本，字段包括 `versionCode`、`versionName`、`apkUrl`、`sha256`、`size`、`changelog`、`publishedAt`、`minSdk` 等。
- 首页启动后自动检查一次，此后每 6 小时检查一次；也可在首页或设置页手动检查。
- 发现新版本后展示版本号、包大小与更新日志；下载显示百分比进度。
- 下载完成后按 `sha256` 校验，通过 `FileProvider` 交给系统包安装器安装。
- 首次安装需要「安装未知应用」权限，界面会引导到系统授权页。

### 网关二进制单独更新

- 只替换 magpie 程序本体，不重装整包。
- 检查顺序：先请求更新源同级的 `gw/gw.json` 清单（快）；失败后回退到 `yetone/magpie-releases` 最新 release 中的 `magpie-cli-android-arm64` 资源。
- 下载写入应用私有目录的 `gateway-bin/magpie`，校验文件大小与 `sha256`（清单提供时），成功后自动重启网关启用新版本。
- 新二进制启动后最多探测 15 秒；端口未就绪则自动回退到 APK 内置版本。设置页也提供手动「回退内置版本」。

### 后台保活（四层兜底 + 三项加固）

| 层级 | 机制 | 周期 / 触发 | 说明 |
| --- | --- | --- | --- |
| 1 | `GatewayService` 前台服务 | 常驻 | `dataSync` + `specialUse` 双前台类型，常驻通知，`START_STICKY` |
| 2 | 服务内看门狗 | 每 10 秒 | 检测到子进程已退出立即重启 |
| 3 | `AlarmManager` 精确闹钟 | 每 5 分钟 | 系统不允许精确闹钟时退化为非精确；服务销毁或任务被划掉时另发 1.5–2 秒快速补拉 |
| 4 | `JobScheduler` 周期任务 | 每 15 分钟（弹性 5 分钟） | `setPersisted(true)`，可跨重启 |
| 加固 | 1×1 透明悬浮窗 | 常驻 | 需要悬浮窗权限，提升进程可见性、降低被冻结概率 |
| 加固 | `PARTIAL_WAKE_LOCK` | 服务生命周期 | 锁屏/后台时保持 CPU 唤醒，保证网关持续响应 |
| 加固 | 开机广播 | 开机 / 应用更新 / 解锁 | 按「开机自启」设置自动拉起 |

### 国产 ROM 后台冻结（「挂久了会停」的真因）

- 部分国产 ROM（ColorOS / MIUI / HyperOS 等）的 `cached_apps_freezer` 会冻结后台进程：被冻进程的端口仍 `LISTEN` 但不 `accept`，外部连接表现为超时；进程内看门狗也被一起冻住，代码层救不回来。
- 修复在系统侧，用 adb 完成（关冻结器 + standby active + Doze 白名单）：
  ```bash
  adb shell settings put global cached_apps_freezer disabled   # 关冻结器
  adb shell settings get  global cached_apps_freezer           # 回读核对
  adb shell settings put global cached_apps_freezer default    # 还原
  adb shell dumpsys deviceidle whitelist +com.usemagpie.app    # Doze 白名单
  ```
- App 内「设置 → 后台保活 → 保活体检」会显示冻结器当前值（`disabled` 为已关）与 Standby 档位，方便判断是否要在系统侧修复。
- 代码层已加固：看门狗在「进程存活但面板连续 5 分钟无响应」时判定卡死并 `restartAsync()`（原只看进程存活会漏掉假死）。

## 架构

```
┌──────────────────────────────────────────────────────────┐
│ MainActivity（单 Activity + Navigation Compose）          │
│   Home / Panel / Providers / Usage / Log / Settings      │
│                      │                                   │
│              ViewModel + StateFlow（MVVM）                 │
└──────────────────────┼───────────────────────────────────┘
                       │
┌──────────────────────▼───────────────────────────────────┐
│ core/                                                     │
│  GatewayManager     网关进程生命周期与状态                 │
│  GatewayService     前台服务、看门狗、悬浮窗、WakeLock      │
│  AlarmScheduler     精确闹钟与快速补拉                     │
│  KeepAlive          JobScheduler 与系统设置跳转            │
│  Settings           设置持久化（SharedPreferences）        │
│  Providers          供应商读写                             │
│  Usage              用量聚合                               │
│  LogBus             日志总线与环形缓冲                     │
│  UpdateChecker      App 版本检测                           │
│  GatewayUpdater     网关二进制单独更新                     │
│  ApkInstaller       APK 下载、校验与系统安装               │
└──────────────────────┼───────────────────────────────────┘
                       │ ProcessBuilder
              ┌────────▼────────┐
              │  libmagpie.so   │  magpie Go 网关
              └─────────────────┘
```

### 进程模型

- `GatewayManager` 是进程级单例，负责启动、停止、重启、健康探测（面板端口 / 网关端口）与运行时长维护。
- `GatewayStatus` 通过 `StateFlow` 暴露给 UI；`LogBus` 同时向日志页广播输出并保留最近 2000 行。
- `GatewayService` 在前台服务中持有进程并运行 10 秒看门狗；服务被系统回收时由闹钟与 JobScheduler 兜底重建。

### 数据位置

以下路径均相对于应用私有目录：

| 路径 | 内容 |
| --- | --- |
| `files/gateway/` | magpie 的 `HOME` 工作目录 |
| `files/gateway/.config/magpie/providers.json` | 供应商配置 |
| `files/gateway/.config/magpie/usage.jsonl` | 请求用量日志 |
| `files/gateway/.config/magpie/caller-keys.json` | 网关密钥 |
| `files/gateway/.config/magpie/gateway.json` | 网关自身状态与版本 |
| `files/gateway-bin/magpie` | 单独下载的网关二进制 |
| `files/gateway-bin/version.txt` | 已下载二进制的版本标记 |
| `cache/updates/` | 下载的 APK 更新包 |

## 目录结构

```
magpie-app/
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/usemagpie/app/
│       │   ├── App.kt                 # Application：预初始化设置与开机自启
│       │   ├── MainActivity.kt        # 单 Activity + 导航
│       │   ├── core/                  # 网关进程、设置、数据、更新、保活
│       │   └── ui/                    # Compose 页面、ViewModel 与主题
│       ├── jniLibs/arm64-v8a/
│       │   ├── libmagpie.so           # 上游 magpie android-arm64 二进制
│       │   └── libmagpiebun.so        # bun 运行时
│       └── res/                       # 图标、主题、网络安全配置等
├── build.gradle.kts
├── settings.gradle.kts
├── gradle/libs.versions.toml          # 依赖版本目录
└── gradle.properties
```

## 构建

### 环境要求

- JDK 17 或更高版本
- Android SDK Platform 34（compileSdk / targetSdk 均为 34）
- Android SDK Build-Tools 与 Platform-Tools
- 仅支持 `arm64-v8a` 设备

### 构建命令

```bash
./gradlew assembleRelease
```

产物位于 `app/build/outputs/apk/release/`。

> 若当前检出目录没有随附 Gradle Wrapper（`gradlew`），可在 Android Studio 中打开项目由 IDE 生成，或使用本机已安装的 Gradle 执行 `gradle assembleRelease`。

### 构建与验证

离线构建与验收命令（Linux / macOS，arm64 或 x86_64）：

```bash
export ANDROID_HOME=<Android SDK 路径>
export GRADLE_USER_HOME=<Gradle 缓存路径>

./gradlew :app:compileReleaseKotlin --offline --no-daemon   # 最快编译验证
./gradlew :app:testDebugUnitTest   --offline --no-daemon    # 单测（14 个用例）
./gradlew :app:assembleDebug       --offline --no-daemon    # CI 跑的就是这个

./gradlew :app:assembleRelease -Pmagpie.dropBun=false --offline --no-daemon  # 标准包（含 Bun）
./gradlew :app:assembleRelease -Pmagpie.dropBun=true  --offline --no-daemon  # 轻量包（剔除 Bun）
```

- 产物在 `app/build/outputs/apk/release/`；再用 `zipalign` 对齐、`apksigner` 签名。
- 发布证书 SHA-256 应为 `1cede7e318f64238cff38814c646ce184ba15d2fb0c96a50e4edf3098da97e5d`（即 `1cede7e3…da97e5d`）；`apksigner verify` 对不上说明签名配置被改过。

### 签名配置

发布签名从项目根目录的 `local.properties` 读取（该文件不应提交到版本库）：

```properties
magpie.keystore=<签名文件路径>
magpie.storePassword=<store 密码>
magpie.keyAlias=<key 别名，默认 magpie>
magpie.keyPassword=<key 密码>
```

- keystore 类型固定为 `PKCS12`。
- 当 `magpie.keystore` 未配置或文件不存在时，release 构建产出未签名包，方便他人直接构建验证。
- Android Studio 通常还会在该文件中写入 `sdk.dir` 指向本机 Android SDK。

### 版本信息

版本号在 `app/build.gradle.kts` 的 `defaultConfig` 中维护（`versionCode` / `versionName`），界面展示的是运行时读取的已安装包版本。

### 网关二进制需自行放置

本仓库**不包含** magpie 网关二进制，需要自己放进对应目录后构建才能跑起来：

| 文件 | 路径 | 大小 | 说明 |
|---|---|---|---|
| `libmagpie.so` | `app/src/main/jniLibs/arm64-v8a/` | 约 100 MB | magpie 网关本体（arm64），必填 |
| `libmagpiebun.so` | `app/src/main/jniLibs/arm64-v8a/` | 约 86 MB | Bun JS 插件运行时，可选 |

不入库的原因很简单：两个文件加起来近 190 MB，塞进 git 会把仓库撑爆、每次 clone 都要拖着全部历史。

- 从 `yetone/magpie-releases` 发布物取对应 arm64 版本的二进制，`libmagpie.so` 直接用；Bun 运行时按其发布说明取 `bun-linux-aarch64` 后改名。
- Android 10+ 禁止执行应用数据目录里的文件（noexec），所以 Bun 必须作为 native library 随包分发，运行时由 `MAGPIE_BUN` 指到 `nativeLibraryDir`（见 `core/GatewayManager.kt`）。
- **轻量包**：`./gradlew :app:assembleRelease -Pmagpie.dropBun=true` 会在打包时剔除 `libmagpiebun.so`（APK 约 80 MB → 45 MB）。这样构建的包没有 JS 插件运行时，插件类供应商的额度/模型列表不可用；App 会在首次启动时自动写入 `plugins.json`（`global.enabled=false`）关掉插件宿主，避免网关反复尝试下载 Bun 失败。
- 缺少 `libmagpie.so` 时 `findGatewayVersion()` 会回落为 `0.0.0-dev`，构建仍能过但 App 起不了网关。

## 使用提示

1. 首次启动会请求通知权限（Android 13+），用于显示网关前台服务通知。
2. 建议在「设置 → 后台保活」中开启悬浮窗权限，并将电池优化设为「不限制」，否则部分厂商 ROM 可能冻结后台。
3. 需要其他设备接入时，在设置中打开「允许局域网访问」，并使用首页展示的网关地址与密钥。
4. 网关密钥必须先在 magpie 面板的 Gateway 页面创建；本应用不会伪造密钥。

## 上游致谢

- 网关本体：`yetone/magpie`（MIT，Go）——统一订阅式 AI 网关。
- 预编译产物：`yetone/magpie-releases`（MIT）——提供 `android-arm64` 发布物。
- 插件运行时：Bun（MIT，Oven）——以 `libmagpiebun.so` 形式随 APK 分发。
- UI 框架：Jetpack Compose、AndroidX（Apache-2.0，Google）；Kotlin、kotlinx.coroutines、kotlinx.serialization（Apache-2.0，JetBrains）。

更完整的第三方组件与许可说明见 [THIRD_PARTY.md](THIRD_PARTY.md)。

## 许可证

本项目采用 MIT License，版权归 `daiyuxiang520` 所有，详见 [LICENSE](LICENSE)。
