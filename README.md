# Phoenix Personal Edition

**Phoenix GR · 4.0.23 (40023)**　面向 Phoenix 1.3.0 相机的独立 Android 摄影风格扩展。

从相机取景页调整色调、颜色和强度，保存摄影配方，并在受支持的 SDR 实况照片上将同一次快门确认的配方用于封面和短片。仓库提供独立 Addon 的源码、构建脚本、调色资源和主机测试。

> **当前为真机验证候选。** 直接保存需要手动选择。成功时会重新编码并只保留调色后的实况，无法从它恢复未调色原始像素。首次验证请用可重拍的场景。

## 使用范围

| 项目 | 说明 |
| --- | --- |
| 目标宿主 | `com.android.camera` 的 Phoenix-1.3.0，版本码 760010300 |
| 独立应用 | `org.phoenixpersonal.gr`，最低 Android 12 / API 31，目标 API 35 |
| 模块 | LSPosed 兼容入口，作用域仅限目标相机。保留原 Bridge，禁止与同一功能的 Full 版本叠加 |
| 摄影风格 | GR III、GR IV 正负片的经典与调校风格，两款彩色电影风格、二维调色、曲线、HSL 及配方 |
| 实况照片 | 原厂保存、另存副本、直接保存，可选短片轻防抖。输入不支持时保留原厂处理 |
| 锁屏快捷拍摄 | 受支持的锁屏会话从原图开始，可选择内置风格。不开放历史媒体、私人配方和设置 |

解锁后，从相册与快门之间的齿轮打开设置。空间不足时，可在摄影风格面板左上角进入。横屏入口位于风格选项。实况保存方式和短片轻防抖可分别设置。

<p>
  <img src="docs/settings.png" width="270" alt="相机设置首页，显示布局和实况摘要">
  <img src="docs/direct.png" width="270" alt="实况保存策略与轻防抖">
</p>

截图来自 Android 主机测试环境。宿主中没有小米相机，图中的授权提示仅代表该环境。

## 本地复现

需要 Python 3.11+ 和 JDK 17。设置 `JAVA_HOME` 后，可先跑四组主机测试。无需连接 Android 设备。

```sh
python -B build.py test
```

编译还需要 Android SDK Platform 36 和 Build Tools 35.0.0。将 `ANDROID_HOME` 指向 SDK 根目录，也可用 `--jdk`、`--sdk` 指定路径。

```sh
python -B build.py build
python -B build.py verify
```

输出为 `build/Phoenix-GR-40023-unsigned.apk`。构建脚本仅调用本地工具，不会下载依赖、签名或连接设备。自行签名的构建不能覆盖使用其他证书的已有安装。

`verify` 按 [40023 文件清单](docs/40023.json) 校验每个未签名条目。同一工具链下可对照 2 个 DEX、AndroidManifest、资源表和 89 项素材。它只验证与此快照的内容一致性。改变源码、素材或编译器版本后，先查看实际差异。

## 代码导航

- [相机加载入口](addon/src/main/java/org/phoenixpersonal/gr/xposed/CameraLoadEntry.java) 检查相机身份和进程，注册预览及拍摄回调。
- [界面与玻璃渲染](runtime/src/main/java/org/phoenixpersonal/gr/palette/) 包括原生控件、动效、交互及诊断。
- [色彩和配方](runtime/src/main/java/org/phoenixpersonal/gr/color/) 负责参数、风格、LUT 编译和持久化。
- [相机会话](runtime/src/main/java/org/phoenixpersonal/gr/runtime/CameraPaletteRuntime.java) 管理生命周期、锁屏状态和快门归属。
- [预览与成片](runtime/src/main/java/org/phoenixpersonal/gr/capture/) 负责预览版本、JPEG、实况封装、编解码和防抖。
- [主机测试](tests/) 覆盖色表、参数、配方、预览请求合并和快门确认。

## 验证边界

该快照已在 Windows 上用 JDK 17 和上述 SDK 完成独立构建，93 项未签名内容与 40023 的参考包相同。早期 Android 17 模拟器探针完成过单条实况写入与重读。最终短片算法在主机对照了 7 组共 350 帧编码前像素。最终版 Android 编解码复测未完成，锁屏实拍、原厂相册回读、功耗、手持防抖及端到端延迟仍需在目标设备上核实。

## 来源

本仓库从 40023 的实际编译输入建立，保留已装配的模块入口、诊断版本和设置声明。这里没有原厂相机 APK、ROM、系统模块、签名材料、设备日志和用户照片。第三方材料及适用声明见 [来源与许可](NOTICE.md)。
