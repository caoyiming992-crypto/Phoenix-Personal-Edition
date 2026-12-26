# 来源与许可

- Phoenix Personal Edition 是个人摄影扩展。GR III、GR IV 等名称标识参考设备及模拟风格。相关商标归各权利人所有。调色结果是独立近似，未获得相机厂商的官方标定或背书。
- 目标宿主为 [Prometheus Camera](https://github.com/benbaobaoshigemi/Prometheus-Camera) 的 Phoenix 1.3.0。此仓库不包含原厂应用、ROM、原 Bridge、Full Camera 或任何启动模块。
- [Prism UI](https://github.com/chen08209/prism_ui/tree/ace24eedff50bcf66c0d052076e6f490629f80a5) 的选中透镜着色器由 Phoenix Personal Edition 适配到 Android AGSL。相关文件的授权和修改说明见 [点此查阅](addon/src/main/assets/phoenix/palette/r2/optics/NOTICE.md)、[GNU GPL v3 原文](addon/src/main/assets/phoenix/palette/r2/optics/GPL-3.0.txt) 及 [Prism 上游声明](addon/src/main/assets/phoenix/palette/r2/optics/PRISM-NOTICE.txt)。
- Xposed 接口声明仅用于编译，构建时排除在运行时 DEX 之外。运行环境由宿主提供。
- 本仓库保留各文件已有的许可及署名。本次公开未另行对整个项目指定统一许可证。

## 调色示例

README 中的三幅预览均由同一张固定测试图经 40023 的 GR IV 负片 V2 LUT 回放生成。测试图含色块、灰阶和以下三幅 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) 图片的裁切与缩放。以下链接指向 Wikimedia Commons 的文件页。

- [Cloudy blue Sky](https://commons.wikimedia.org/wiki/File:Cloudy_blue_Sky.jpg) · Maina Tudu
- [Human with headgear](https://commons.wikimedia.org/wiki/File:Human_with_headgear.jpg) · PxHere contributor (name unavailable)
- [Golden sunset girl](https://commons.wikimedia.org/wiki/File:Golden_sunset_girl_%28Unsplash%29.jpg) · Allef Vinicius

色板与设置页截图来自项目的 Android 宿主测试，未使用个人设备截图。
