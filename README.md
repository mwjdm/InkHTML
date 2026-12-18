# 墨页 · InkHTML

在 Android 平板上打开交互式 HTML 教材，用手写笔直接做批注。可以展开答案、切换章节、查找文字，也可以在表格旁边拉出一块空白写推导。笔迹单独保存在本机，原始 HTML 文件保持不变。

**Android 10 及以上** · Kotlin · Android WebView · 主要测试设备为 OPPO Pad 3 Pro 和 OPPO Pencil

## 第一次使用

1. 在书架打开[内置示例](app/src/main/assets/sample_interactive_notes.html)，或导入本地 HTML 文件、包含网页资源的文件夹。也可以打开网址。
2. 用钢笔在可折叠内容旁写字，试着收起再展开。开启智能锚定后，笔迹会随对应的网页元素显示或隐藏。
3. 空间不够时，拖动蓝框把手向右或向下扩展书写区。双指可在 0.25× 到 3.5× 之间缩放。
4. 复习时可用荧光笔标注答案，再打开背诵遮罩。需要分享时，可导出带批注的 HTML、PDF 或长图。笔迹 JSON 可用于导入和备份。

## 调整书写手感

在书架或阅读器打开 **设置 → 手写笔与防误触设置**。用手写笔在试写区写一个带横折和撇捺的字，再拖动滑杆。试写区会用同一组原始采样点重画，方便看清转角和粗细的变化。保存后只影响新写的笔迹。

| 选项 | 默认值 | 调整建议 |
| --- | ---: | --- |
| 防抖强度 | 55 | 慢写横线发颤时调高，快写感觉笔迹跟不上时调低 |
| 线条平滑 | 45 | 曲线有毛刺时调高，小字转折过圆时调低 |
| 钢笔压感 | 50 | 轻写太细时调高，想用力按下才出粗线时调低 |

三个滑杆的范围均为 0–100。防抖和平滑适用于钢笔、圆珠笔。压感需要在钢笔选项中开启。想和原来的手感对比，可以试用 0 / 0 / 50，点击「恢复默认」即可回到表中的数值。

## 笔迹如何跟随网页

- **书写与显示**　新笔迹在可视区内由 Android 原生画布绘制。整笔移出视口后，网页内的笔迹可交给锚定元素中的 SVG 显示，减少抬笔时的重复叠绘。页边留白仍由原生画布处理。
- **编辑与检索**　支持整笔擦除、局部擦除、套索、图层、撤销和重做。全文检索可定位到隐藏章节中的匹配内容。
- **保存与恢复**　保存不依赖滚动。笔迹和阅读位置通过后台队列写入本地 JSON。网页结构发生变化可能影响锚点定位，重要笔记建议定期导出备份。

## 从源码构建

准备 JDK 17、Gradle、Android SDK 35 和 Platform Tools。项目使用本机安装的 Gradle，已验证的版本为 9.4.1。先配置 Android SDK 路径，可通过 Android Studio 生成本地的 `local.properties`。

```bash
git clone https://github.com/mwjdm/InkHTML.git
cd InkHTML
gradle testDebugUnitTest assembleDebug
```

生成的安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。连接一台已授权调试的设备后运行：

```bash
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

应用包名为 `com.inkhtml.app`。覆盖安装需要签名一致。若换电脑后签名不同，请先从旧应用导出备份，避免卸载时丢失笔记。

## 致谢

感谢以下开源项目的作者、维护者和贡献者公开实现与设计讨论。墨页的[手写输入处理](app/src/main/java/com/inkhtml/app/ink/PenInput.kt)使用 Kotlin 独立实现，下列三个项目提供了设计参考，未直接引入它们的源码或运行库。

| 项目与参考源码 | 对墨页的启发 |
| --- | --- |
| [Xournal++ · StrokeStabilizer](https://github.com/xournalpp/xournalpp/blob/3d18ea0f47721d1ebddfe73e0564f06200bdeab0/src/core/control/tools/StrokeStabilizer.cpp) | 速度相关的平滑、尖角识别和收笔处理。墨页会在慢写时抑制细小抖动，快写时限制笔尖与墨迹的距离，并保护明显折角。 |
| [Rnote · PressureCurve](https://github.com/flxzt/rnote/blob/8f2c599d1a8111b7b47cb4276012bb534309f3ab/crates/rnote-compose/src/style/mod.rs#L324-L360) | 将笔压和笔宽之间的关系做成可调曲线。墨页用一个灵敏度滑杆调整轻重笔的响应。 |
| [Saber · StrokeProperties](https://github.com/saber-notes/saber/blob/4f965d627ece57d2dcf9c7488a6bd5b7eae30ce0/lib/data/tools/stroke_properties.dart) | 将轨迹跟随、线条平滑和压力表现分开调节，方便在跟手性和圆润度之间取舍。 |

### 直接使用的工具和依赖

感谢下列项目提供构建、界面、存储和测试支持。具体版本见[构建配置](app/build.gradle.kts)。

- [Kotlin](https://github.com/JetBrains/kotlin) 与 [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) 提供开发语言及异步任务支持。
- [AndroidX](https://github.com/androidx/androidx) 的 Core KTX、AppCompat、ConstraintLayout、RecyclerView、DocumentFile 和 WebKit 支持系统兼容、界面布局、书架、文件访问及网页交互。
- [Material Components for Android](https://github.com/material-components/material-components-android) 提供应用界面组件。
- [Gson](https://github.com/google/gson) 用于笔迹、配置及备份数据的 JSON 读写。
- [Gradle](https://github.com/gradle/gradle) 与 [JUnit 4](https://github.com/junit-team/junit4) 用于构建和单元测试。

### 开发与验证

感谢 Gemini 和 OpenAI Codex 在故障排查、代码实现和测试方面提供的辅助。书写、擦除和返回书架等体验的调整来自平板实机试写与反馈。

## 项目文档

[系统架构](docs/ARCHITECTURE.md) · [问题与验证记录](docs/BACKLOG.md) · [开发协作约定](AGENTS.md)
