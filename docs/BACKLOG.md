# 待办缺陷与需求看板（BACKLOG）

> 最后更新：2026-12-19<br>
> 使用说明：本文件用于跨会话与多 Agent 协作交接。新会话启动后可直接按优先级认领任务，完成后将状态更新为 `[x]` 并记录验证结果。

---

## P0 — 阻塞性缺陷（优先立即修复）

### [x] TASK-01：修复网页自带搜索框使用即卡死（ANR / WebView 冻结）并正确处理搜索框越界
- **验证结果（2026-12-18）**：已在 `WebAnchorBridge.kt` 引入 `runInternalDomMutation`（配合 `mo.takeRecords()` 排空内部 DOM 变更记录）和 `hasExternalMutations` 过滤；将 `clampVisibleDropdownsToViewport` 改为 rAF 节流（`scheduleClampDropdowns`）与基于 `_inkClampDx` 的幂等写入，彻底消除 `MutationObserver` 同步写 `style.transform` 死循环；导出 `captureHtml()` 时清理临时属性。已通过 `node --check`、18 项单测与 `OPD2401` 覆盖安装。
- **用户反馈**：
  > 「修复网页自带搜索下拉框超出可视区域」没修好，这个功能直接失效，一使用软件就卡死。
- **已定位高概率根因（重要！）**：
  - 在 `app/src/main/java/com/inkhtml/app/web/WebAnchorBridge.kt` 中，`clampVisibleDropdownsToViewport()` 修改了 `el.style.transform` 和 `el.style.maxWidth`；
  - 而 `clampVisibleDropdownsToViewport()` 被放在了 `syncDomInkOverlaysImmediate()` 内，后者会被 `MutationObserver` 回调 `notifyMutated()` **同步触发**；
  - `MutationObserver` 正在监听 `attributes: true, attributeFilter: ['style', ...]`，且 `clampVisibleDropdownsToViewport()` 未受重入保护（也没有对比值变化），导致 `el.style.transform` 赋值 → 立即触发 `MutationObserver` → 再次调用 `clampVisibleDropdownsToViewport()` → 死循环卡死 WebView 主线程！
- **修复方向**：
  1. 在 `WebAnchorBridge.kt` 中引入统一的内部变更保护标志（如 `isInternalDomMutation`，包裹 `clampVisibleDropdownsToViewport`、`renderDomInk`、`applySpacerInternal`），并在修改 `style` 前先做数值/字符串幂等判断（与当前值一致则不写 DOM）。
  2. 排查该网页（`免疫学全重点深度自学报告.html`）的 `.search-dropdown` 实际定位机制（`position: absolute; top: 42px; right: 0; width: 420px` 位于 `.topbar` 内，检查 `.topbar` 或 `.search-wrap` 是否被裁切或超出 `808px` 宽度），改用安全且不触发回流死循环的定位修正（例如在 `rAF` 节流中或仅在可见性/窗口变化时以 `fixed` 或安全 `left/maxWidth` 贴合视口内 `[8px .. vw-8px]`）。
- **涉及文件**：`app/src/main/java/com/inkhtml/app/web/WebAnchorBridge.kt`
- **验收标准**：点击网页自带搜索框输入关键词，软件流畅不卡顿、搜索下拉结果完整显示在可视区域内且可正常点击跳转。

---

## P1 — 核心体验修复与新功能

### [ ] TASK-13：切换知识点后留白消失、笔迹压住正文（2026-12-19 已安装，待使用复测）

- **定位** 复现场景中笔画仍在，留白高度已保存为零。旧版蓝框渐隐后仍能命中拖动区域，滑动可缩掉留白，取消手势也会提交。另有网页切换章节时重建元素、丢失留白节点的路径。
- **修复** 渐隐中或隐藏的把手不再接收触摸，恢复按钮仅在点击抬手时生效。取消拖动回滚尺寸。页面暂时隐藏或重建时，按选择器恢复留白后再测量锚点，重新挂接脱离的 SVG。手动恢复后清除对应记录。
- **验证** 41 项 JVM 单测通过。Chrome 回归脚本覆盖章节隐藏、重建和主动恢复，检查留白数量、下方文字位置与 SVG 坐标。平板独立测试确认隐藏和渐隐时把手不拦截滑动，取消拖动恢复原高度。已备份并修复受影响文档的单项高度，重开核对下段位置与书写时一致。
- **复测** 蓝框渐隐后从原把手区域上滑，搜索另一个知识点并返回，再退出重开。核对留白、笔迹和下段位置。

### [ ] TASK-12：小蓝框识别、拉伸后笔迹跟随与渐隐（2026-12-19 本地已安装，待真笔复测）

- **现象** 在同一知识点的短段落上写字时，蓝框可能包住整节。上方增加留白后，文字下移而部分笔迹不动。保存和离屏交接与锚点选择是两条独立流程。
- **原因与调整** 原先优先选最外层卡片或整个折叠区域，邻近笔画还可能互相覆盖锚点。现在多点采样优先定位段落、列表项、标题或表格行，缩放时用锁定排版宽度判断页边。插入独立标签的留白，避免挤占后续 div 的同类序号。拖动时立即重测锚点，松手后同步整份 SVG。
- **旧笔记** 拖动或恢复时按布局变化前的相对位置，给原本绑在祖先容器、中心采样点落在下方子块内的笔画细化锚点。保留原笔画点。无法确定归属或没有独立子元素的内容保留原锚点。
- **验证** 41 项单测通过，OPD2401 覆盖安装成功。Chrome 脚本覆盖段落、列表、折叠区、表格、缩放横移、插入留白和恢复。文字与 SVG 同移 146 CSS px，恢复误差为零。平板独立测试中原生笔迹 Y 从 160 到 306 再回 160。手动推进动画，透明度从 1 降至 0.25 后重新落笔可回到 1，完整渐隐结束为 0。
- **实机验收** 在同一卡片的第二段先写字，不滚屏，在第一段触发蓝框下拉再恢复。滚出并返回后重复，检查新旧笔迹和表格。等约 4 秒观察 320 ms 渐隐，渐隐中继续书写。确认后再勾选。

### [x] TASK-11：连续书写掉帧、笔迹跟手性（2026-12-19 用户确认，v1.0.1）
- **现象** 用户反馈书写不够流畅。旧版 gfxinfo 累计 19,231 帧中 1,555 帧超时，包含非书写操作。
- **改动** 用 RenderNode 复用已落笔内容的绘制指令，笔尖预览、悬浮光标和蓝框动画独立绘制。视口、锚点、图层和笔迹变动时更新缓存。手写笔按下时请求无缓冲输入。新笔画留在原生层期间跳过重复的全量 SVG 同步，保留保存、锚点解析和离屏交接。
- **验证** 39 项单测通过，OPD2401 覆盖安装成功。在平板独立进程中生成 300 条每条 32 点的压感笔迹，连续 3 轮各 100 个输入事件。每轮输入处理和绘制指令记录耗时中位数从 2.070 / 2.600 / 2.752 ms 降至 0.027 / 0.018 / 0.015 ms。未包含系统输入排队、WebView、GPU 和屏幕显示时间。
- **回归步骤** 在笔迹密集处快速连写、画长线、触发蓝框，再缩放、擦除、撤销、滚出屏幕后返回，确认跟手、无残影、无闪烁和跳动。

### [x] TASK-10：连续缩放或落笔后页面大幅跳动（2026-12-18 实机验收通过）

**验收结果**　用户在 OPPO Pad 3 Pro（OPD2401）上连续缩放并用笔书写，确认页面不再跳动。

- **复现**　在文档中段放大并横移，再缩小、放大或立即落笔。即使没有手掌接触、没有写字，也可能整页向右跳，或缩小后偏离原阅读位置。
- **定位**　录屏中至少 6 次横跳超过 1000 屏幕像素。旧实现先锁定缩放比例，随后又放宽网页的缩放范围。后续布局刷新会改变视口并将横向滚动位置清零。无笔输入的对照实验也能复现，排除了必须由掌缘触发的假设。
- **修复**　由原生画布处理双指缩放。每次缩放只设置一次网页视口，保持 CSS 排版宽度不变。等新布局与实际比例稳定后再恢复焦点，超时也不使用上一轮比例计算位置。移除接近 1 倍时的自动吸附，保留手动回正。
- **输入处理**　缩放尚未落定时暂存新输入。先过滤手掌再识别双指手势，混合触点单独提取笔尖坐标与历史采样。
- **验证**　Debug 构建成功，39 项单测通过。实机同页进行 6 轮缩放和布局刷新。在 1.72 倍对照中，修复前横向位置由 204 变为 0，修复后保持 204，单位为 CSS 像素。

**回归步骤**　选定长文中段偏右的一行文字，放大并横移，跨过 1 倍缩小后再放大。先不落笔观察，再立即写几笔，最后直接返回书架。检查文字是否仍在双指焦点附近、横向位置是否意外归零、落笔是否带动整页移动。

### [x] TASK-09：放大后单指横移与双指平移
- 本项记录手势平移修复。后续复现的网页重排跳动及最终验收见 TASK-10。
- 横移已有改善，缩小后再放大偶发右上跳动。改为等页面布局落定，以实际页面左边界与焦点计算网页滚动及留白，下一轮手势等前一轮预览结束再取坐标。35 项单测通过，已覆盖安装 OPD2401，用户确认缩放和平移已恢复正常。
- 放大后单指横移统一网页与留白坐标，锁定阅读高度，阻止误触纵向惯性。保留双指近等距平移，关闭系统单指快速缩放。33 项单测通过，已覆盖安装 OPD2401。
- 取消松手后 85/190 ms 的重复滚动，按实际缩放稳定值单次定位。新触摸取消旧定位，连续缩放忽略旧 viewport 回调。已通过构建和单测，覆盖安装 OPD2401。

### [ ] TASK-08：可调书写防抖、平滑与钢笔压感（待手写复测）
- 2026-12-18：手写笔设置新增滑杆及可回放的钢笔试写区。默认 55 / 45 / 50，原始输入 0 / 0 / 50。仅对新笔迹处理，不修改已存笔迹。28 项单测通过，已覆盖安装 OPD2401。

### [x] TASK-07：连续擦除卡顿（用户确认正常）
- 2026-12-18：单次手势按笔迹实例缓存边界，局部擦除按命中位置替换，网页按触控事件批量删除对应路径。24 项单测通过，JS 增量删除检查通过，已覆盖安装 OPD2401。用户反馈擦除正常。

### [x] TASK-06：阅读器直接返回书架卡顿（用户确认正常）
- 2026-12-18：移除返回与暂停时重复的同步写入和 WebView 重绘。暂停仅提交变化快照，应用级队列合并写盘，立即重开优先读取待写版本。缩略图改为空闲时 PixelCopy。
- 22 项单测通过，已覆盖安装 OPD2401。523 笔文档两次无新增笔迹返回，系统日志 performPause 均为 2 ms，之前为 428–817 ms。用户反馈退出已正常。

### [ ] TASK-02：彻底消除写字抬笔瞬间“闪一下才落到纸上”
- **待真机手写复测（2026-12-18）**：上一版仍有粗细和色调跳变。新笔迹在可视区内仅由原生画布绘制，锚点照常保存，视口稳定且整笔离屏后才允许 SVG 接管。等待锚点时保持预览层级，避免弹窗裁切。19 项单测通过，已覆盖安装 OPD2401。请复测连续书写、弹窗内书写和滚出后返回。
- **验证结果（2026-12-18）**：已在 `WebAnchorBridge.kt` 的 `renderDomInk` 中改用 `<g class="inkhtml-paper-group">` 与 `<g class="inkhtml-strokes-group">` 按 `data-stroke-id` 做增量 Diff 更新（已有笔迹不再清空重建）；新增笔画改用逐笔双 `requestAnimationFrame` + 合成器落帧延迟（不透明笔 `48ms`、荧光笔 `18ms`）平滑交接，删除/套索选中的笔画则即时回退原生层；同时补齐 `InkOverlayView.handleShapeTouch` 的 `pendingAnchorStrokeIds` 保护。已通过单测与真机安装。
- **用户反馈**：
  > 「消除每写完一笔“闪一下才落到纸上”」没有修好，现在有概率不闪，但是还是高概率闪。
- **根因分析**：
  1. **全量清空重建 `<svg>`**：在 `WebAnchorBridge.kt` 的 `renderDomInk()` 中，每次新增 1 笔都会执行 `while (svg.firstChild) svg.removeChild(svg.firstChild)` 把该锚定区域内所有已有 `<path>` 全部删掉再重建，导致整组笔迹闪一下。
  2. **1 帧 `requestAnimationFrame` 早于 Chromium 真正上屏**：rAF 回调在 Blink 提交帧之前触发，Android 端收到 `onDomRenderedInk` 后提前 1~2 帧清除了原生 `InkOverlayView` 上的对应笔画，在 Chromium 合成器真正交换到 SurfaceFlinger 前出现空白帧。
- **修复方向**：
  1. **增量 Diff 更新 SVG**：在 `renderDomInk()` 内按 `path.getAttribute('data-stroke-id')` 做增量增删，已有笔画的 `<path>` 绝不销毁重建，仅追加新增 `<path>` 或删除已擦除的 `<path>`。
  2. **双 rAF + 短延迟安全交接**：新增笔画改用两层 `requestAnimationFrame`（或 `requestAnimationFrame` + ~32ms），确保 Chromium 已完成合成上屏后再通知 `InkOverlayView` 隐藏原生层对应笔画；同时核对不透明笔迹与半透明荧光笔的叠绘表现（荧光笔可优先用更精确的帧同步避免双重变深闪烁）。
- **涉及文件**：`app/src/main/java/com/inkhtml/app/web/WebAnchorBridge.kt`、`app/src/main/java/com/inkhtml/app/ink/InkOverlayView.kt`
- **验收标准**：连续快速书写 20 笔（钢笔、圆珠笔、荧光笔），新笔落纸与已有笔迹均无肉眼可见闪烁。

---

### [x] TASK-03：在设置中增加「蓝框渐显触发笔画数」可调节项
- **验证结果（2026-12-18）**：已在 `StylusConfig` 新增向后兼容字段 `anchorFrameRevealStrokeCount: Int = 8`，在 `PreferencesStore.parseStylusConfigJson` 中持久化并做旧配置回退与 `1..20` 范围钳制；在 `dialog_stylus_settings.xml` 与 `Dialogs.kt` 增加滑块调节控件（关闭蓝框开关时自动置灰禁用），并与 `InkOverlayView` / `WorkspaceTouchContainer` / `ReaderActivity` 实时联动。已补充单测并验证通过。
- **用户反馈**：
  > 「超 8 笔缓慢渐显」这个在设置加个调节，可以自己调节笔画。
- **需求细化**：
  1. 在 `StylusConfig`（`app/src/main/java/com/inkhtml/app/model/InkModels.kt`）新增字段（带默认值，如 `anchorFrameRevealStrokeCount: Int = 8`），并在 `PreferencesStore.kt` 中持久化读写。
  2. 在手写笔/阅读器设置弹窗（`app/src/main/res/layout/dialog_stylus_settings.xml` + `app/src/main/java/com/inkhtml/app/ui/Dialogs.kt`）增加滑块或步进调节控件（例如范围 `1 ~ 20` 笔，实时显示当前值如「同一区域连续书写 8 笔后渐显拓展蓝框」；若关闭蓝框开关则联动置灰或隐藏）。
  3. 将配置传入 `InkOverlayView.kt`，替换硬编码的 `BLUE_FRAME_STREAK_THRESHOLD = 8`。
- **涉及文件**：`model/InkModels.kt`、`data/PreferencesStore.kt`、`ui/Dialogs.kt`、`res/layout/dialog_stylus_settings.xml`、`ink/InkOverlayView.kt`、`ui/ReaderActivity.kt`、`web/WorkspaceTouchContainer.kt`
- **验收标准**：设置页可自由调节触发笔画数并重启持久化，调整后立即生效（如设为 2 笔则连写超 2 笔渐显，设为 15 笔则超 15 笔渐显）。

---

### [x] TASK-04：页内检索升级为「全文件检索」（支持检索隐藏章节 / 翻页标签页内容）
- **验证结果（2026-12-18）**：已在 `WebAnchorBridge.kt` 注入全文件 JS 检索引擎（`findInDocument` / `findNavigate` / `findJumpTo` / `clearFind`），跨隐藏 `.chapter-panel`/`.panel`/`[role="tabpanel"]`/`<details>` 全文扫描，跳转时自动切章展开、按原始文本节点无损包裹/还原 `<mark class="inkhtml-find-hit">` 并刷新 DOM 锚点与笔迹；在 `activity_reader.xml` / `item_find_result.xml` / `ReaderActivity.kt` 升级为全文件检索栏 + 可折叠下拉结果预览列表（显示所属章节与关键词高亮摘要，点击直达）。已补充单测并验证通过。
- **用户反馈**：
  > 「检索」加成全文件检索，也就是能检索到其他翻页页面的内容。
- **问题背景**：
  - 当前使用的是 `WebView.findAllAsync(query)`，Chromium 原生只搜索当前可见 DOM 文本，像单页多章教材（例如 `.chapter-panel`、`[role="tabpanel"]`、`.tab-content`、`display: none` 或折叠 `<details>`）里非当前页的内容全部搜不到。
- **实现方案**：
  1. 在 `WebAnchorBridge.kt` 注入**全文件 JS 检索引擎**：
     - 遍历整份 `document.body` 的所有文本节点（忽略 `script/style/noscript/.inkhtml-*`），同时扫描当前可见页面、隐藏的翻页/章节面板（`.chapter-panel`、`[role="tabpanel"]`、`.tab-pane`、`.slide`、`[hidden]`）以及未展开的 `<details>`。
     - 为每条命中记录：所属章节/面板标题（如从关联导航按钮或面板内 `h1/h2` 提取）、上下文摘要片段（前后 ~20 字）、节点路径与字符偏移。
  2. 点击上一条 / 下一条或结果列表某一项时：
     - 若目标位于隐藏章节/面板中，自动激活对应面板（优先触发网页原生切换按钮如 `.nav-ch-btn[data-ch=...]` / `[aria-controls=...]` 或调用 `switchChapter` / 切换 `.active` class，并自动展开祖先 `<details>`）；
     - 给命中词加上醒目高亮标记（`<mark class="inkhtml-find-hit">` / 当前选中 `.inkhtml-find-active`），平滑滚动定位到视口中央，并自动刷新 DOM 锚点与笔记显示；
     - 关闭检索栏时完整还原所有 `<mark>` 节点（合并相邻文本节点，不污染原 DOM 与导出 HTML）。
  3. 在 `activity_reader.xml` 的检索栏下方可附带紧凑的下拉结果预览（显示所属章节与摘录，点击直达，同时保留 `↑`/`↓` 和 `当前/总数` 快捷切换）。
- **涉及文件**：`web/WebAnchorBridge.kt`、`ui/ReaderActivity.kt`、`res/layout/activity_reader.xml`
- **验收标准**：在第 1 章打开检索栏搜索第 8 章的术语或正文，能统计出全文件全部命中数，点击下一条/结果项可自动翻页到第 8 章并高亮滚到目标位置；关闭检索栏后高亮清除且不留 DOM 垃圾。

---

### [x] TASK-05：再次进入文件自动回到上次离开时的阅读位置
- **验证结果（2026-12-18）**：已在 `InkDocument` 新增向后兼容字段 `lastDocScrollYCss`、`lastCanvasZoom`、`lastActivePanelKey` 并在 `NoteRepository.normalizeDocument` 中做旧 JSON 兼容归一化；`WebAnchorBridge.kt` 实时上报当前激活章节/标签页与 CSS 纵坐标，`ReaderActivity.kt` 在切章、滚动静止、切后台与返回时持久保存，再次打开时按「恢复章节/面板 → 应用 Spacer → 锁定视口与缩放并定位精确 CSS 纵坐标 → 刷新锚点与 DOM 笔迹」顺序无冲突还原。已补充单测并验证通过。
- **用户反馈**：
  > 加一个功能就是再次进入文件回到上次离开时的位置。
- **现状与不足**：
  - `InkDocument` 虽然已有 `lastScrollX` / `lastScrollY` / `lastScale`，但存在 3 个问题导致重新打开无法准确回到上次位置：
    1. 未保存当前所处的**页面/章节状态**（例如单页多章 HTML 的当前激活章节 `data-ch` / hash / 活跃 tab，或者本地网页自身用 JS 状态切换后的章节），导致重进总回到第 1 章顶部；
    2. 仅在 `onPageFinished` 里延迟 `150ms` 执行一次 `scrollTo`，容易被 `applyViewportLockForCurrentWidth` 的 `forceSnap`（`280ms`）或异步布局冲掉；
    3. 应该直接保存缩放无关的**文档 CSS 纵坐标（`lastDocScrollYCss`）**、**缩放倍率（`lastCanvasZoom`）**与**页面/章节状态（`lastPageStateJson` 或 `lastRouteHash` + `lastActiveChapterSelector`）**。
- **实现方案**：
  1. 在 `InkModels.kt` 的 `InkDocument` 新增向后兼容字段：`lastDocScrollYCss: Float = 0f`、`lastCanvasZoom: Float = 1f`、`lastActivePanelKey: String = ""`（记录当前激活章节/tab 标识，如 `chId` 或 `#id` + `location.hash`）。
  2. 退出/切后台（`saveDocumentNow` / `saveAndCaptureThumbnail`）以及周期自动保存时，从 JS Bridge 采集当前激活章节标识与精确的 `window.scrollY`（CSS 像素）同步写入 `InkDocument`。
  3. 再次进入 `ReaderActivity` 时，在 `onPageFinished` → `applyLockedViewport` 完成后：先恢复上次激活章节/Hash（如有），再恢复 `lastCanvasZoom` 与精确的 `lastDocScrollYCss` 滚动位置（并同步触发一次 `refreshAllDomAnchors` 与 `syncDomInkNow`）。
- **涉及文件**：`model/InkModels.kt`、`web/WebAnchorBridge.kt`、`ui/ReaderActivity.kt`
- **验收标准**：翻到第 5 章中段（含缩放状态），返回书架或杀掉 App 重开，再次点进该文件后自动停在第 5 章原阅读行位置，且笔迹对齐无偏移。

---

## 推荐多 Agent 并行拆分策略

在新会话中可直接按以下 3 个独立工作包并行推进（先由主 Agent 完成 `InkModels.kt` + `PreferencesStore.kt` 字段补充，再并行派发）：

1. **Agent A（Web Bridge 专家）**：负责 `TASK-01`（修搜索框死循环卡死 + 视口内贴合）与 `TASK-02`（增量 SVG Diff + 双帧无闪烁交接），独占 `WebAnchorBridge.kt` + `InkOverlayView.kt` 同步部分。
2. **Agent B（全文件检索 & 位置记忆专家）**：负责 `TASK-04`（全文件跨章检索 JS + 检索栏 UI）与 `TASK-05`（章节/滚动位置保存与恢复），协同 `ReaderActivity.kt` + `activity_reader.xml`。
3. **Agent C（设置与交互细节专家）**：负责 `TASK-03`（蓝框触发笔画数设置项与 `InkOverlayView` 动态阈值联动），修改 `Dialogs.kt` + `dialog_stylus_settings.xml` + `InkModels.kt`/`PreferencesStore.kt`。
