# PSA 车机屏幕区域（仅供 Android 9 测试 AVD）

这个动态资源覆盖层使用 Android 原生 SystemUI 和 WindowManager 内边距，不修改、重签或遮盖工具箱 APK。参考实车 1920×720、213 dpi 截图，目标为：

- 左导航栏：128 px，覆盖全高；
- 右侧顶部状态栏：80 px；
- 工具箱原生 `Frames: content`：`[128,80][1920,720]`，即 1792×640。

保留 AOSP SystemUI 的图标、状态内容及导航键行为。原厂图标、空调状态与交互不属于此覆盖层。1920×720 是应用横屏与截图的有效尺寸，AVD 把 720×1920 当成自然方向，使用 270° 横屏触发 Android 9 原生左导航栏。

## 原厂固件比对（静态）

在本机只读分析 Android 9 完整 OTA，并校验重建的 system / vendor 分区与 OTA 元数据中的 SHA-256 一致。实际显示以实车截图和 system 的 `ro.sf.lcd_density=213` 为准。关键资源和宿主关系：

- `system/framework/framework-res.apk`：`navigation_bar_width = 128px`，`status_bar_height_landscape` 引用固定 `80px` 的 `status_bar_height_portrait`。
- `system/priv-app/PSA_SystemUI/PSA_SystemUI.apk`（`com.android.systemui`）：原厂 `StatusBar` 为两个窗口接入插件 View；`PluginClassLoader` 加载 `com.android.systemui.plugin.Plugin`。
- `system/app/PSA_SystemUIPlugin/PSA_SystemUIPlugin.apk`：顶部 `systemui_status_bar.xml` 自身固定为 `80px`；包含定制空调界面。左栏 `systemui_navigation_bar.xml` 使用定制 `NavigationBarView`。只读取 APK 内相关 PNG 头，确认原厂背景尺寸依次是 `128×720` 和 `1920×80`（`nodpi`）；没有复制资源到模拟器。
- 模拟器只复刻尺寸和应用内边距：不安装厂家 SystemUI、插件或背景，不模拟原车型联动。覆盖层使用固定 px 复现上述空间。

## 在新的隔离 AVD 上复现

1. 先按上一级 AVD 指南建立 Android 9 ARM64 测试 AVD，完成系统配置并装好工具箱。不要选真实设备或已有用途的 AVD。关闭这个新 AVD，备份其 `config.ini`，然后只设 `hw.lcd.width=720`、`hw.lcd.height=1920`、`hw.initialOrientation=landscape`，保留 `hw.lcd.density=213`。修改后不要对这个 AVD 再执行会重写尺寸的 `setup.sh`。
2. 启动对应 AVD。到项目根目录运行以下命令，把名称和串号按实际 AVD 替换。覆盖层使用仓库已有 AOSP userdebug 测试签名；与正式工具箱 APK 分开构建。

```bash
export ANDROID_SDK_ROOT="$HOME/Library/Android/sdk"
export JAVA_HOME="$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home"
bash tools/android-car-boot/avd/car-chrome/build.sh
bash tools/android-car-boot/avd/car-chrome/enable.sh psa_api28_release emulator-5580
```

3. 打开工具箱的横屏主界面。默认 AOSP Launcher 本身可能固定竖屏，这不影响工具箱。用 `adb -s emulator-5580 shell dumpsys window windows` 看工具箱窗口的 `Frames: content=`，而不是只看整个 App 的复合窗口 `mFrame`。覆盖层如果显示已启用但旧系统进程还在用旧尺寸，只重启这个 AVD 的 Android，再运行 `enable.sh` 以确认方向；不要擦除数据。

## Mac 横屏启动

在 Mac 上，Android 的 270° 横屏和宿主 Emulator 窗口方向是独立的。在无设备外框的 720×1920
自然底板配置中，从 Device Manager 直接冷启动时，宿主窗口可能仍是竖的，即使 AVD 的 Startup
orientation 已设为 Landscape。要从 Mac 可靠横屏打开，请在项目根目录用：

```bash
python3 tools/android-car-boot/avd/car-chrome/launch-macos.py psa_api28_release 5580 --open-toolbox
```

此入口也支持已在运行的同名 AVD。脚本只读取指定本地控制台进程的主窗口宽高，确认竖窗时只发一次
Emulator 内建 `rotate`，已经横屏则不再旋转。冷开时，脚本会等宿主旋转引发的 Android 自动旋转
事件稳定后，只锁一次 270°，避免左导航栏稍后跳回右侧。带 `--open-toolbox` 时，它只打开原已安装工具箱，并连续验证至少 12 秒
的 213 dpi 和实际内容区域 `[128,80][1920,720]`，不按应用里的按钮。不带该参数时不打开任何 Android 应用。保留 720×1920 的自然底板，不能用
改回自然横板的方法来修 Mac 窗，否则 Android 的左侧原生导航栏可能回到右边。

## 恢复

先核对 `adb -s emulator-5580 emu avd name` 返回指定 AVD 后，执行 `adb -s emulator-5580 shell cmd overlay disable --user 0 com.bandwa.avd.carchrome` 和 `adb -s emulator-5580 uninstall com.bandwa.avd.carchrome`，恢复先前的 `accelerometer_rotation` / `user_rotation`。最后关闭这个 AVD，把备份的 `config.ini` 原样复制回去，再单独启动它。没有修改共享 SDK 镜像，也不需要更换或重装工具箱 APK。
