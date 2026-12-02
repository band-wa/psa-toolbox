# 代码风格

本项目是车机专用工具箱：运行在 PSA Android 9 车机（arm64 系统，TBOX 侧为 32 位 ARM），同时包含 Android 应用、注入宿主应用的 hook、以及手工交叉编译的 C 代理。风格目标是**让新代码看起来像周围已有的代码**：可读、可维护、改动面小。

本规范按仓库**现有代码**提炼（不是理想模板）；与既有代码不一致时，以“局部一致 + 最小改动”为先。注释规范单独成文，见 [comment-style.md](comment-style.md)；模块边界与依赖方向见 [architecture.md](architecture.md)。

参考：

- [Kotlin Coding Conventions](https://kotlinlang.org/docs/coding-conventions.html)
- [Android Kotlin 风格指南](https://developer.android.com/kotlin/style-guide)
- [Compose API Guidelines](https://github.com/androidx/androidx/blob/androidx-main/compose/docs/compose-api-guidelines.md)
- [Google Java Style Guide](https://google.github.io/styleguide/javaguide.html)
- [Linux Kernel Coding Style](https://www.kernel.org/doc/html/latest/process/coding-style.html)

## 总则

- **与现有代码一致**：同一文件/同一 feature 内保持统一；不为个人偏好重排既有代码。
- **KISS / YAGNI**：能删就删；不写暂时用不到的抽象、参数、接口。
- **车机特定，不做跨 ROM 防御**：只适配已确认的 PSA Android 9 车机与 TBOX 固件；不写 `Build.MODEL`/ROM 探测分支，不做多套兼容实现。
- **失败可诊断**：系统能力（ADB、su、D-Bus）失败时写日志/状态，不抛异常穿透 UI，也不弹无意义弹窗。
- **不加工具链**：仓库没有 ktlint/detekt/spotless，格式化依赖 IDE（Android Studio 默认 Kotlin 风格）；不新增格式化或静态检查依赖。

## 模块与包结构

Gradle 模块：`:app`（壳 + feature）、`:core`（纯业务与系统能力）、`:ui`（通用 Compose 组件/主题/弹窗）、`:service`（常驻服务、广播、安装）、`:hook`（注入端，Java/AIDL）、`:tools:android-car-boot:service`（AVD 底座）。

- 依赖方向固定：`app → core / ui / service`，`service → core / ui`，`core → hook`；不要反向依赖，不要在 `ui` 里依赖 `app`。
- feature 包采用三件套：`XxxRoute.kt`（Composable 入口 + ViewModel 注入 + 生命周期）、`XxxViewModel.kt`（`@HiltViewModel` + `StateFlow`）、`XxxUIState.kt`（`data class`，字段全部带默认值）。
- `core/.../util/` 放可独立测试的工具；车机链路（ADB、su、D-Bus 代理）集中在 `util/tbox/`；APK 解析/签名/下载在 `util/apk/`、`util/apktools/`。
- 通用 UI 组件放 `ui/.../component/`，业务组件留在 feature 包内。
- `tools/` 下为手工构建件（C 代理、stub 生成脚本），不参与 Gradle；新增同级工具需自备 README/构建脚本。
- 新增 feature 的归属与落地步骤按 [architecture.md](architecture.md) §5 的决策表执行。

## 命名

- 包名：`com.bandwa.openadb.<module>.<层>`，全小写，与目录一致。
- 类/对象/接口：`UpperCamel`；无状态工具用 `object`（如 `ADBControl`、`ShellUtils`）。
- 函数/属性/局部变量：`lowerCamel`；布尔值/判断型用 `is`/`has`/`should` 前缀（`shouldRunUserSh`、`isOnlyUnlockTrunk`、`isProxyStateUsable`）。
- 常量：`UPPER_SNAKE_CASE`，放 `companion object` 或 `object` 内；日志 tag 用 `private const val TAG = "Xxx"`（本仓库统一放 companion/object，不散落在文件顶层）。
- Compose 颜色 token/资源名：`snake_case`（`success_500`、`md_theme_dark_surfaceTint`）。
- 回调参数：`onXxx`，lambda 参数放在参数列表最后；可复用组件 `modifier: Modifier = Modifier` 放第一个参数。
- 文件名 = 主类名；一个文件一个公开类/对象。
- 禁止：拼音缩写（`dj`、`xx`）、无意义泛名（`data`、`info`、`obj`）、单字母除循环下标/泛型外。

## Kotlin 语言与格式

- 4 空格缩进；行宽以 100 字符为目标（与 [comment-style.md](comment-style.md) 一致），超出时优先拆结构而不是硬折长表达式；历史文件约 1% 长行保留，不做批量重排。
- import：逐条展开、不用通配符；由 IDE 排序（大致字母序，历史文件存在个别顺序偏差，就近保持一致即可）。
- 表达式函数：单表达式直接用 `=`（`fun openADB(): String? = applyPort(...)`）。
- 多行参数/调用保留尾随逗号；参数超过 3–4 个或多行时按一行一个参数。
- `when`：对 sealed/枚举穷举，不写 `else`；多行分支之间空一行。
- 可空处理：优先 `?:` 早返回或给默认值，其次 `as?` 安全转换；避免 `!!`（现有 8 处均为前文已判空的取值，如已判空的 `infoDialogContent`、`filter { it.costPerKm != null }` 之后的 `costPerKm`；新增代码用局部变量 + 判空早返回）。
- 数据模型/UIState 用 `data class`，字段给默认值；集合优先 `List`/`Set`，只在确实需要改时用 `Mutable*`。
- 不可变优先：属性 `val`；`var` 仅用于局部可变状态或必须赋值的属性。
- 用 `if/when` 表达式赋值，代替 `var x = ...; if (...) x = ...` 的写法。
- 不写 Java 风格 getter/setter；属性直接暴露，需要计算属性用 `val x get() = ...`。

## Compose

- 分层：`XxxRoute` 只做 VM 注入、`collectAsStateWithLifecycle`、生命周期回调与 `XxxScreen(...)` 调用；`XxxScreen` 只接收 `uiState` 与事件 lambda，不接触 ViewModel。
- 状态收集：`val uiState by viewModel.uiState.collectAsStateWithLifecycle()`。
- 状态提升：临时 UI 状态（弹窗开关、输入串）用 `remember { mutableStateOf(...) }` 放在 Screen；业务状态放 ViewModel 的 `StateFlow`。
- 文案：中文直接硬编码在 Composable 里（本仓库现状，不新增 `strings.xml`）；面向用户的短提示用 `Toast`，确认类交互用 `LiquidDialog`。
- 预览：`@Preview` 放在 `ui/.../preview/` 或同文件底部，使用项目主题包装（`PSAHelperThemePreview`）；弹窗类预览可指定 `device = TABLET`。
- 禁止：在 Composable 内直接做 IO、文件/网络访问、阻塞调用；需要时通过 ViewModel 事件触发。

## 并发与生命周期

- ViewModel 内协程用 `viewModelScope.launch`；阻塞 IO 用 `withContext(Dispatchers.IO)` 或 `viewModelScope.launch(Dispatchers.IO)`（现有两种写法并存，随周边文件保持一致）；切主线程用 `withContext(Dispatchers.Main)`。
- 非 ViewModel 的后台逻辑（广播接收器、服务）用 `CoroutineScope(SupervisorJob() + Dispatchers.IO)`（或复用已有 scope 字段），并注意生命周期内可取消。
- 状态暴露：`private val _uiState = MutableStateFlow(...)` + `val uiState = _uiState.asStateFlow()`；更新用 `_uiState.update { it.copy(...) }`，不直接对 `_uiState.value` 重新赋值。
- 页面生命周期：Route 用 `DisposableEffect` 在进入/退出时调用 `onPageVisible()`/`onPageHidden()`；ViewModel `onCleared()` 注销监听、释放资源。
- 单例：`object` + `@Volatile` 状态；Activity/Service 引用不得被单例或 ViewModel 长期持有，Context 统一注入 `ApplicationContext`。
- 禁止：`GlobalScope`、无取消的长轮询、在 Composable 里 `launch` 后忘记 stop；需要常驻的循环提供明确 `stop()`。

## 日志与错误处理

- 每个类/文件一个 `TAG`：`private const val TAG = "XxxVM"`；同类日志共用。
- 日志消息用英文短句（`"root proxy init failed"`），参数用模板拼接；不要写中文日志（UI 文案除外）。
- 异常记录格式：`"${e.javaClass.simpleName} ${e.message}"`；需要堆栈时用 `Log.e(TAG, msg, e)`。
- 何时只进 logcat：系统调用失败、权限/环境不满足、用户无法直接处理的错误（车机场景不弹窗、不打断操作）。
- 何时提示用户：用户主动操作的即时结果（如“清理缓存成功”）用 `Toast`；需要确认的破坏性操作用对话框。
- 工具函数返回错误用 `String?` 约定（`null` = 成功，非空 = 错误描述），不把底层异常直接抛给 UI。
- 敏感信息（VIN、IMSI、AppKey、签名、私有地址）不得写入日志、状态文件或提交内容。

## 测试

- JUnit4 纯 JVM 单测，放 `core/src/test/`、`service/src/test/`；`:app` 目前无测试（现状）。
- 类名 `XxxTest`；测试方法两种并存：`lowerCamelCase` 或反引号描述句（如 ``fun `parseHex rejects invalid input`()``，同一文件内保持一致）。
- 断言用 `org.junit.Assert.*`（`assertEquals`/`assertTrue`/`assertNull` 等），不引入断言库或 Mock 框架。
- 测试不连接设备、不依赖真实时间/网络；依赖 socket、进程、机器状态的部分抽成纯函数或可注入参数后再测。
- 新增解析逻辑、状态机、协议编解码必须带单测；C 代理没有单测（现状，靠 AVD/真机日志与状态文件验证）。
- 常跑命令：`./gradlew :core:testDebugUnitTest :service:testDebugUnitTest`。

## C 工具代码（tools/tbox-proxy）

- 4 空格缩进、K&R 花括号；内部函数一律 `static`；函数/变量 `snake_case`，宏 `UPPER_SNAKE_CASE`。
- 单文件、最少依赖：只链接车机自带的 `libdbus-1`/`liblog`（与 `build.sh` 一致），不引入新库。
- 错误处理：写 `stderr`（英文）或状态文件 `msg=`；不因单次失败退出，外层循环重连；用户不可见。
- 状态文件：先写临时文件再 `rename()` 原子替换；每次写完整一行（含协议版本号），字段顺序固定便于 app 解析。
- 注释用中文且只写约束/魔法值（如协议版本、超时原因）；文件顶部不加版权/变更日志。
- 构建只能通过 `build.sh`（需要 `NDK`/`DBUS_DEV`/`CAR_LIBS`），产物直接写入 `app/src/main/assets/`；不要在 Gradle 中编译。
- 禁止：在代理里做与“读信号→写状态”无关的功能；把 DBus/协议细节泄漏到 app 层。

## 提交信息

- 格式：`type(scope): 中文主题`；`type` 用 `feat`/`fix`/`refactor`/`style`/`chore`/`docs`/`test`，`scope` 用模块或子系统名（`app`、`service`、`ui`、`tbox`）。
- 主题后空一行写正文：说明原因、影响面、验证方式；可以分条。
- 示例（与仓库现有提交一致）：

  ```
  feat(tbox): 通过 TBOX D-Bus 读取机油温度与冷却液温度
  fix(service): 加油记录浮层按应用内容区居中
  style(ui): 工具箱个性化设置三项改为横排
  ```

- 一个提交只做一件事；不混功能改动与格式化/重排；不提交构建产物、`local.properties`、密钥。
- 不写 `WIP`、`临时提交`、`再改一下` 之类信息；描述能让后来者看懂“为什么”。

## 审查清单

- [ ] 与周边代码风格一致，没有无关重排
- [ ] 没有新增无用抽象、依赖、资源
- [ ] 命名符合本规范，无拼音/泛名/魔法字符串
- [ ] Compose 按 Route/Screen 分层，状态提升正确，用 `collectAsStateWithLifecycle`
- [ ] 协程在 `viewModelScope`，长轮询可取消，ViewModel 不持有 Activity
- [ ] 日志英文、TAG 统一，异常带 `simpleName + message`
- [ ] 用户可操作失败有提示，其余只进 logcat
- [ ] 新解析/协议逻辑有 JVM 单测，测试命令通过
- [ ] C 改动不破坏状态文件语义与原子写，仍只用 `build.sh` 构建
- [ ] 提交信息符合格式，无敏感信息
