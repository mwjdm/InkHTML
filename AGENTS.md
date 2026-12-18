# AGENTS.md — 墨页（InkHTML）多 Agent 协作规范

本文档为所有参与本仓库开发、调试、重构与评审的 AI Agent 提供统一上下文、架构红线和并行分工边界。开始任何修改前请先阅读本文档与 [docs/BACKLOG.md](./docs/BACKLOG.md)。

---

## 1. 不可违背的红线（Hard Invariants）

1. **绝不修改 `applicationId`**（保持 `com.inkhtml.app`），绝不卸载重装或清空用户平板 `files/notes/`、`files/library/` 里的真实笔记数据。
2. **绝不修改用户的原始 HTML 文件**（如桌面或已导入的教材文件），所有排版/表格/下拉框/检索适配均通过软件注入层（`WebAnchorBridge`）在运行时完成。
3. **保持锁定 CSS 布局宽度（`lockedLayoutWidthCss`）**：禁止通过改动 `<meta viewport>` 布局宽度破坏媒体查询与既有锚点坐标；缩小通过调整 `WebView` 宽度（高度恒为 `MATCH_PARENT`）实现，避免触发 Chromium 硬件绘制的窗口高度白块裁切。
4. **DOM `MutationObserver` 防死循环铁律**：在 `WebAnchorBridge.kt` 注入的 JS 中，凡是 `MutationObserver` 监听了 `attributes: ['style', 'class']`，任何由我方代码主动修改 DOM 样式/属性的操作（如 `renderDomInk`、弹窗定位修正、spacer 更新）**必须**受重入保护开关（如 `isInternalDomMutation`）包裹，严禁在同步回调里无保护修改 `el.style.*` 导致无限循环卡死主线程。
5. **交付节奏**：用户偏好快速增量验证（修改 → `gradle testDebugUnitTest assembleDebug` → `adb install -r`），除非用户明确要求，不要在平板上执行冗长的自动滑动/截屏 UI 审核循环。

---

## 2. 模块所有权边界（便于多 Agent 并行协作）

为减少合并冲突，多 Agent 并行开发时推荐按以下 5 个清晰域划分职责：

| 协作域 | 核心文件 | 职责边界 |
| --- | --- | --- |
| **A. Web 桥接与 DOM 渲染域** | `web/WebAnchorBridge.kt`<br>`web/InkWebView.kt` | 注入 JS Bridge、DOM 锚点解析、DOM 原生 `<svg>` 笔迹层、表格行 spacer、弹窗/下拉框视口约束、全文件跨章节检索 JS 引擎 |
| **B. 笔迹引擎与手势画布域** | `ink/InkOverlayView.kt`<br>`ink/InkGeometry.kt`<br>`ink/UndoManager.kt`<br>`ink/StylusButtonHandler.kt`<br>`web/WorkspaceTouchContainer.kt` | 120Hz 原生实时绘制、SVG 路径生成、蓝框渐显动画与阈值、橡皮/套索、巨大画布 `0.25x~3.5x` 缩放与阻尼惯性 |
| **C. 阅读器界面与交互域** | `ui/ReaderActivity.kt`<br>`ui/FloatingInkToolbar.kt`<br>`ui/Dialogs.kt`<br>`res/layout/activity_reader.xml`<br>`res/layout/view_floating_toolbar.xml`<br>`res/layout/dialog_*.xml` | 顶栏/悬浮工具栏/融合停靠、检索栏 UI、图层管理弹窗、手写笔与阅读器设置弹窗、阅读位置保存与恢复编排 |
| **D. 书架、存储与本地服务域** | `ui/MainActivity.kt`<br>`ui/DocumentAdapter.kt`<br>`data/LibraryRepository.kt`<br>`data/NoteRepository.kt`<br>`data/PreferencesStore.kt`<br>`model/InkModels.kt`<br>`server/LocalHtmlServer.kt` | 数据模型（`InkDocument`、`StylusConfig`）、JSON 持久化、偏好设置、文档导入与本地 HTTP 服务 |
| **E. 导出与测试域** | `export/HtmlExporter.kt`<br>`export/PdfAndImageExporter.kt`<br>`app/src/test/java/...` | 离线 HTML/PDF/长图导出、几何与导出单元测试 |

> **跨文件协调约定**：若涉及修改 `InkModels.kt`（例如给 `StylusConfig` 或 `InkDocument` 新增字段），务必给新字段提供向后兼容的默认值，保证旧版 JSON 反序列化不崩溃、不丢数据，并由协调者/主 Agent 优先合并模型变更。

---

## 3. 测试设备与构建验证标准

- **主力测试设备**：OPPO Pad 3 Pro（`OPD2401`，屏幕 `2120×3000`，`density = 2.625`，可使用已授权的无线调试设备）。
- **每次改动最低验收门槛**：
  1. `gradle testDebugUnitTest assembleDebug` 返回 `BUILD SUCCESSFUL`，全部单元测试通过（0 failures / 0 errors）。
  2. 为新增的纯 Kotlin 算法/逻辑（几何、路径、模型序列化、导出等）补充对应单测。
  3. 覆盖安装到在线设备并确认返回 `Success`；更新 [docs/BACKLOG.md](./docs/BACKLOG.md) 中对应条目的状态。
