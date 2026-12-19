# 系统架构说明（ARCHITECTURE）

## 1. 目录结构

```text
app/src/main/java/com/inkhtml/app/
├── InkHtmlApplication.kt         # 全局初始化（WebView.enableSlowWholeDocumentDraw、本地服务、仓库）
├── model/
│   └── InkModels.kt              # 全部核心数据模型（DocumentItem/InkDocument/InkLayer/InkStroke/DomAnchor/BrushSettings/StylusConfig）
├── data/
│   ├── LibraryRepository.kt      # 文档书架管理、HTML 导入、缩略图缓存
│   ├── NoteRepository.kt         # 笔记 JSON 持久化（files/notes/<docId>.json）
│   └── PreferencesStore.kt       # SharedPreferences（笔刷、工具栏位置/融合态、手写笔设置）
├── server/
│   └── LocalHtmlServer.kt        # 本地回环 HTTP 服务，用于加载多资源 HTML 文件夹
├── web/
│   ├── InkWebView.kt             # WebView 封装（scale 同步、offscreenPreRaster、viewport 回调）
│   ├── WorkspaceTouchContainer.kt# 巨大画布容器：统一 0.25x~3.5x 双指缩放、防闪烁冻结帧、阻尼惯性滚动、掌托防误触、留白平移
│   └── WebAnchorBridge.kt        # Kotlin <-> JS 双向桥接：DOM 锚定、DOM 内嵌 SVG 笔迹层、表格行 spacer、视口锁定
├── ink/
│   ├── InkOverlayView.kt         # 全屏原生绘制层：120Hz 实时笔迹、页边留白点阵画布与笔记、橡皮/套索、蓝框识别与拖拽扩展
│   ├── InkGeometry.kt            # 坐标变换、压感笔锋轮廓、平滑路径、SVG 路径生成、荧光笔端点降噪、命中与拆分
│   ├── UndoManager.kt            # 撤销/重做操作栈
│   └── StylusButtonHandler.kt    # OPPO Pencil 双击切换、笔身滑动翻页屏蔽与事件监听
├── ui/
│   ├── MainActivity.kt           # 首页书架（导入、收藏、排序、搜索）
│   ├── DocumentAdapter.kt        # 书架卡片适配器
│   ├── ReaderActivity.kt         # 阅读与批注主页面协调器
│   ├── FloatingInkToolbar.kt     # 可拖拽悬浮工具栏（支持吸顶融合、二级调节浮窗）
│   └── Dialogs.kt                # 图层管理、导出分享、手写笔设置、取色器弹窗
└── export/
    ├── HtmlExporter.kt           # 离线带笔迹 HTML 导出
    └── PdfAndImageExporter.kt    # PDF / 长图 / 缩略图导出
```

---

## 2. 核心设计原理

### 2.1 混合双层笔迹渲染（Native Live + DOM-Embedded SVG）

| 层级 | 负责内容 | 关键机制 |
| --- | --- | --- |
| **原生层 (`InkOverlayView`)** | 1. 正在书写的笔画与尚未离屏的新笔迹<br>2. 等待锚点解析的暂态笔画（`pendingAnchorStrokeIds`）<br>3. 超出网页左右边界的留白笔记<br>4. 套索选中拖拽、悬停光标、橡皮圈、蓝框手柄 | 永远保持 `MATCH_PARENT × MATCH_PARENT` 覆盖整个画布；`effectiveScrollX = webScrollX + extraPanX - paperLeftPx`。 |
| **DOM 层 (`WebAnchorBridge` 注入 SVG)** | 已交给网页绘制的页内笔画（含卡片、段落、表格行、`<details>`、动态弹窗、`__doc_root__` 兜底） | 挂载在锚定元素或非裁剪祖先容器内的 `<svg class="inkhtml-dom-ink-layer">`，不设高层 `z-index`，由浏览器合成器 120fps 原生处理侧栏/顶栏/弹窗遮挡与折叠跟随。 |

- **DOM 局部坐标换算**：笔画点 `pt` 相对锚定元素 `border-box` 左上角的 CSS 坐标为 `(pt.x - anchor.initialRectLeft, pt.y - anchor.initialRectTop)`；SVG 定位通过 `elRect - hostRect - hostBorder + hostScroll` 做到 0px 偏移对齐。
- **表格行特殊处理**：表格单元格统一归属至 `<tr>`；SVG 不直接插入 `<tr>/<table>`（避免匿名单元格异常），而是挂载到表格外层非裁剪容器；行向下扩展通过修改该行单元格 `padding-bottom` 实现（不增删 `<tr>`，避免后续行 `nth-of-type` 偏移与斑马纹错乱）。

#### 蓝框与局部重排

- `pickCanonicalAnchor` 优先保留动态弹窗和整行表格语义，正文选段落、标题、列表项等局部块。用锁定排版宽度判断页边，传给 `elementFromPoint` 的坐标减去布局滚动量。
- 开始调整前，`blocksBelow` 采集下方子块相对旧容器的位置。`AnchorBlock.kt` 用相对偏移换算旧笔迹的初始锚点，保留笔画坐标。该步骤只在操作相关区域时运行。
- `inkhtml-spacer` 不参与原网页的 `div:nth-of-type` 编号。每次更新留白后立即重测已跟踪的锚点，原生层根据新位置重录 RenderNode。蓝框动画单独绘制。抬手后提交完整的网页笔迹和自动保存。
- 蓝框渐隐后不再接收手指拖动。留白尺寸独立保存在 `anchorExpansions`。网页切换章节时，`restoreSpacers` 先恢复缺失的占位元素，再测量下游锚点。只在节点缺失、尺寸变化或重新显示时写入 DOM。
- 除 JVM 单测外，安装 Playwright 和 Chrome 后可在项目根目录运行 `node tools/test-blue-frame.cjs`，使用合成页面测试局部命中、缩放和平移、留白及 SVG 跟随。

### 2.2 巨大画布与统一缩放（`0.25x ~ 3.5x`）

- **`<= 1.0x`（缩小总览 / 横屏 1:1 居中）**：`InkWebView` 高度恒为 `MATCH_PARENT`，通过收窄居中宽度为 `containerW * z` 并锁定 `<meta viewport width=lockedW>`，让 Chromium 按原生 1:1 屏幕分辨率完整渲染整屏高度（彻底规避 Chromium 硬件绘制超屏白块裁切）。
- **`> 1.0x`（放大细节）**：`InkWebView` 保持满宽，调整 viewport 目标缩放为 `fitScale * z`。
- **视口约束**　每次提交缩放时，将 `initial-scale`、`minimum-scale` 和 `maximum-scale` 一次性设为同一目标值。下一次双指缩放由原生容器重新计算目标值。不要在后续动画帧放宽范围，否则页面重排可能清零 `scrollX`。复现和验证见 [TASK-10](BACKLOG.md)。
- **定位时序**　先等 WebView 新布局可绘制，再由 `ZoomSettlement` 确认实际比例稳定且接近目标。仅当前请求可恢复一次焦点。等待期间暂存新输入，避免新一笔使用过渡帧坐标。
- **双指交互**：全程由 `WorkspaceTouchContainer.unifiedScaleDetector` 提供 120fps GPU 预览，松手时通过轻量 `freezeBitmap` 桥接 Chromium 视口落定与双轴滚动还原，消除跳转闪烁。
- **滑动手感**：主页面竖向滚动与留白画布滚动统一接入 `2.4x` 摩擦阻力的 `OverScroller`，点击、侧栏与弹窗内部滚动保持原生透传。

### 2.3 数据存储结构

- 笔记文件：`files/notes/<docId>.json`（对应 `InkDocument`）。
- 关键持久化字段：`lockedLayoutWidthCss`、`lastScrollX`、`lastScrollY`、`lastScale`、`activeLayerId`、`layers`（每层含 `strokes`，每条含 `points` 与可选 `DomAnchor`）、`anchorExpansions`。
- 兼容原则：任何新增字段必须带默认值，不得破坏旧 JSON 读取。
