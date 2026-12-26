# Phoenix Personal Edition

**Phoenix GR 4.0.23 · 40023 · 预发布**　适用于 Phoenix 1.3.0 的独立 Android 相机扩展

在相机取景页拖动色板，调整色调、颜色和强度。拍摄受支持的实况照片时，可以把按下快门时已生效的配方同时用于 JPEG 封面和动态短片。

**[下载签名 APK · 9.38 MiB](https://github.com/caoyiming992-crypto/Phoenix-Personal-Edition/releases/download/v4.0.23/Phoenix-GR-40023.apk)**　[预发布说明](https://github.com/caoyiming992-crypto/Phoenix-Personal-Edition/releases/tag/v4.0.23)　[SHA-256 校验文件](https://github.com/caoyiming992-crypto/Phoenix-Personal-Edition/releases/download/v4.0.23/Phoenix-GR-40023.apk.sha256)

[功能介绍](#功能介绍) · [界面截图](#界面截图) · [兼容性](#兼容性) · [安装教程](#安装教程) · [实况保存](#实况保存) · [更新日志](#更新日志) · [本地复现](#本地复现)

> [!IMPORTANT]
> 只适用于下表所列的 Phoenix 相机。40023 尚未完成小米真机验收。首次试拍建议选择「仅原厂」或在解锁后「另存副本」。**「直接保存」成功后只保留调色实况，无法恢复未调色原件。**

## 功能介绍

| 拍摄时 | 可以做什么 |
| --- | --- |
| 选择风格 | 在 GR III、GR IV 正负片的经典版与调校版之间切换，也可选两款彩色电影风格。风格为独立模拟。 |
| 实时调色 | 在二维色板上横向调颜色、纵向调色调，单独调节风格强度。进阶控制包含 HSL、色彩分级与曲线。 |
| 保存配方 | 收藏、整理和备份配方，导入或导出 JSON。可为四个后摄镜头角色分别保留偏好。 |
| 调整界面 | 选择沉浸或分区布局，切换风格页快门到左、中、右，调整触觉及色板、刻度的局部光学效果。 |
| 拍摄实况 | 可选原厂输出、调色副本或单条调色实况。轻防抖只处理输出短片，略裁四边，保留原厂防抖控制。 |
| 锁屏快拍 | 每次从原图开始。受支持的锁屏入口可用内置风格，设置、私人配方和历史照片保持隔离。 |

## 界面截图

### 在同一张画面上试色

| 色板居中 | 向右上拖动 | 向左下回拖 |
| :---: | :---: | :---: |
| <img src="docs/pad-center.png" width="148" alt="色板白色触点居中"> | <img src="docs/pad-drag.png" width="148" alt="右上拖动，触点和附近点阵放大"> | <img src="docs/pad-reverse.png" width="148" alt="触点反向移动到左下"> |
| ![中性位置的风格输出](docs/preview-center.png) | ![向右上调色后的输出](docs/preview-drag.png) | ![向左下调色后的输出](docs/preview-reverse.png) |

以上使用 **GR IV 负片 V2，强度 100%**。上排为实际色板控件，下排为该位置绑定的 LUT 对同一张 [CC0 测试图](NOTICE.md#调色示例) 的输出。主机回放使用 40023 签名包内的资源，画面未经过手机传感器或相册编码。

### 配方与设置

| 摄影配方 | 相机设置 | 实况保存方式 |
| :---: | :---: | :---: |
| <img src="docs/recipes.png" width="240" alt="配方管理、备份和导入导出"> | <img src="docs/settings.png" width="240" alt="取景布局、风格页快门和光学材质设置"> | <img src="docs/direct.png" width="240" alt="实况直接保存及短片轻防抖设置"> |

三图均为 Android 主机环境中的应用界面。测试环境没有小米相机，右图的授权提示反映该环境。

## 兼容性

| 检查项 | 要求或限制 |
| --- | --- |
| 相机 | **Phoenix-1.3.0**，包名 `com.android.camera`，版本码 `760010300`。入口会核对宿主身份。仅包名相同的其他相机不适用。 |
| Android | 最低安装版本 Android 12（API 31），目标 API 35。达到最低版本不保证厂商接口兼容。 |
| 扩展环境 | 已有可用的 LSPosed 兼容环境，清单声明的最低 Xposed API 为 93。Phoenix GR 只选择主用户的「相机」。 |
| 共存 | 保留原 Phoenix 相机和 Prometheus Camera Bridge 的配置。不要同时启用同一功能的 Full Camera。无需新增 KernelSU 模块。 |
| 拍摄条件 | 建议先用后摄普通「拍照」、全屏或 9∶16、JPEG、原厂滤镜「原图」。其他模式、HEIC、RAW 和特殊 HDR 封装不保证个人调色输出。 |
| 实况格式 | 仅接收符合封装约定的 SDR JPEG + MP4。短片输入 AVC 或 HEVC，可带 AAC，输出视频为 AVC。最长 6 秒、240 帧，总载荷上限 40 MiB。 |
| 验证进度 | 已验证主机构建、色彩回放和首轮 Android 17 模拟器实况读写。最终版 Android 编解码复测未完成。小米 14 Ultra 上的锁屏实拍、相册回读、速度、发热与手持防抖待验证。 |

## 安装教程

1. **确认环境并备份。** 已装 40022 的用户先在「相机界面设置 → 列表与备份」备份界面设置，在「摄影配方」备份独立配方库。相机内部的配方、草稿和自定义 LUT 请另外备份。首次安装可直接核对上表。
2. **安装签名包。** 等现有照片写入结束并退出相机。打开 [v4.0.23 的 Assets](https://github.com/caoyiming992-crypto/Phoenix-Personal-Edition/releases/tag/v4.0.23)，下载 `Phoenix-GR-40023.apk`，用系统安装器安装或同证书覆盖更新。GitHub 自动生成的 Source code 压缩包只含源码。遇到签名冲突或系统拒绝时停止，保留现有应用和数据。
3. **核对作用域。** 在 LSPosed 主用户下启用 Phoenix GR，只勾选相机 `com.android.camera`。保留原 Bridge 的全部已有勾选。不要为 Phoenix GR 勾选系统框架、相册或其他应用。
4. **检查读取权限。** 从桌面打开 Phoenix GR → 相机界面设置，打开「启用个人相机界面」。在「诊断与权限」查看状态，缺少权限时点「重新授权相机读取界面设置」。
5. **重开相机进程。** 确认没有拍摄、录像或写入后，结束旧相机进程，从桌面进入后摄普通「拍照」。打开摄影风格，选择一款风格并拖动色板。先检查取景颜色与强度归零，再试拍可重拍的静物。

**从相机返回设置**　解锁后点相册与快门之间的齿轮。空间不足时打开摄影风格，在竖屏色板左上点齿轮，横屏用「风格选项 → 相机界面设置」。点「完成」返回相机。

<details>
<summary>核对安装包、签名与下载完整性</summary>

包名为 `org.phoenixpersonal.gr`，版本为 `4.0.23`（40023），大小 9,835,097 字节。沿用 40022 的项目测试证书。以下两个 SHA-256 分别用于检查文件内容和签名身份。

| 对象 | SHA-256 |
| --- | --- |
| APK 文件 | `fec119ad448ece25349476bb15ef066e25505af77883055ab3dff75d9021fcad` |
| 签名证书 | `f44129fc9c2d09e5de7a7bcc6bbe12200e6112771eea64806eb664c88e8f76a6` |

在下载目录内用 PowerShell 核对文件。若已安装 Android SDK Build Tools，还可用 `apksigner` 检查 v3 签名和证书。

```powershell
Get-FileHash -Algorithm SHA256 -LiteralPath .\Phoenix-GR-40023.apk
apksigner verify --verbose --print-certs Phoenix-GR-40023.apk
```

</details>

## 实况保存

先解锁，在「相机界面设置 → 实况 → 实况保存方式」选择输出，再回到相机打开原厂实况。普通照片的「另存个人 SDR JPEG 副本」独立控制，无需为实况开启。

| 保存方式 | 解锁状态下成功拍摄 | 锁屏时 |
| --- | --- | --- |
| 仅原厂 | 保留原厂实况，调色只用于预览 | 仅预览 |
| 另存副本 | 保留原厂实况，另存一条封面和短片均已调色的实况 | 仅预览 |
| 直接保存 | 只发布一条重新编码的调色实况，**不保留未调色原件** | 受支持的入口可使用内置风格直接保存 |

锁屏快拍时重新选择内置风格，使用非零强度，等画面更新并显示「实况 · 直接保存」后再按快门。显示「实况 · 仅预览」或「锁屏 · 仅预览」时只会保存原厂效果。格式不支持、配方尚未生效或处理超时时，会退回原厂路径。解锁后在系统相册核对条目数量、封面、长按播放和声音。

**出现异常时**，遇到黑屏、持续崩溃、重复保存、错色或异常发热请停拍。等待写入结束后，将实况改回「仅原厂」并关闭轻防抖。必要时只停用 Phoenix GR 并重开相机进程，保留原相机、Bridge 和应用数据。变更只影响后续拍摄。

## 更新日志

### [4.0.23 · 40023](https://github.com/caoyiming992-crypto/Phoenix-Personal-Edition/releases/tag/v4.0.23)　预发布

- 修复锁屏会话清空直接保存选项的问题。快门重新确认当前相机、镜头和已生效的配方，避免使用上一张照片的调色参数。
- 增加从取景页和摄影风格面板进入设置的齿轮。设置首页展示取景与保存选项，并提供实况、材质、触觉、诊断快捷入口。
- 减少重复色彩计算与短片数据搬运，优化轻防抖对平移和小角度旋转的处理。尚未验证手机端整体速度。

<details>
<summary>此前版本的功能演进</summary>

| 版本 | 变化 |
| --- | --- |
| 40022 | 新增实况直接保存，符合条件时仅写入一条调色实况。 |
| 40021 | 实况封面与短片使用同一份配方生成副本。锁屏会话独立使用内置风格。 |
| 40020 | 在受支持的实况拍摄模式下开放实时调色预览。 |
| 40019 | 加入 GR IV 正负片 V2，保留经典版和 GR III 调校。 |
| 40018 | 加入 GR III 正负片 V2，保留经典版。 |

</details>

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

## 验证范围与来源

参考构建在 Windows 上用 JDK 17 和上述 SDK 复现了 93 项未签名内容。早期 Android 17 模拟器探针完成单条实况写入和重读，最终短片算法在主机对照了 7 组共 350 帧编码前像素。主机和模拟器结果不代表小米相机实测。

仓库保留已装配的模块入口、诊断版本和设置声明。原厂 APK、ROM、系统模块、签名私钥、设备日志和用户照片不随仓库提供。第三方材料及署名见 [来源与许可](NOTICE.md)。
