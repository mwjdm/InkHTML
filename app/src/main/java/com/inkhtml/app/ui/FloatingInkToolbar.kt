package com.inkhtml.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import androidx.core.content.ContextCompat
import com.inkhtml.app.R
import com.inkhtml.app.databinding.ViewFloatingToolbarBinding
import com.inkhtml.app.model.BrushSettings
import com.inkhtml.app.model.EraserMode
import com.inkhtml.app.model.InteractionMode
import com.inkhtml.app.model.ShapeType
import com.inkhtml.app.model.ToolType

class FloatingInkToolbar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    interface Listener {
        fun onBrushChanged(settings: BrushSettings)
        fun onModeChanged(mode: InteractionMode)
        fun onUndoClicked()
        fun onRedoClicked()
        fun onToggleVisibilityClicked(visible: Boolean)
        fun onToggleHighlighterMaskClicked(enabled: Boolean)
        fun onFindInPageClicked()
        fun onRequestCustomColor(currentColor: Int)
        fun onToolbarPositionChanged(centerXRatio: Float, topYRatio: Float)
        fun onToolbarDragStateChanged(isDragging: Boolean, visualTopPx: Float)
        fun onToolbarUndockRequested(fingerRawX: Float, fingerRawY: Float)
    }

    var listener: Listener? = null

    var isDockedMode: Boolean = false
        private set

    private val binding = ViewFloatingToolbarBinding.inflate(LayoutInflater.from(context), this, true)

    private var brush = BrushSettings()
    private var mode = InteractionMode.ANNOTATE
    private var inkVisible = true
    private var highlighterMaskEnabled = false

    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragStartTransX = 0f
    private var dragStartTransY = 0f
    private var popoverTopOffsetApplied = 0f
    private var ignoreCurrentDragGesture = false
    private val undockThresholdPx = dp(28).toFloat()

    init {
        setupDragHandle()
        setupToolButtons()
        setupPopoverControls()
        renderColorDots()
        refreshUi()
    }

    fun setState(
        settings: BrushSettings,
        interactionMode: InteractionMode,
        visible: Boolean,
        highlighterMask: Boolean = highlighterMaskEnabled
    ) {
        brush = settings
        mode = interactionMode
        inkVisible = visible
        highlighterMaskEnabled = highlighterMask
        renderColorDots()
        refreshUi()
    }

    fun setUndoRedoEnabled(canUndo: Boolean, canRedo: Boolean) {
        binding.btnUndo.isEnabled = canUndo
        binding.btnUndo.alpha = if (canUndo) 1f else 0.35f
        binding.btnRedo.isEnabled = canRedo
        binding.btnRedo.alpha = if (canRedo) 1f else 0.35f
    }

    fun isPopoverVisible(): Boolean = binding.popoverCard.visibility == View.VISIBLE

    fun isPointInsideToolbar(rawX: Float, rawY: Float): Boolean {
        if (isPointInsideView(binding.mainPillCard, rawX, rawY)) return true
        if (isPopoverVisible() && isPointInsideView(binding.popoverCard, rawX, rawY)) return true
        return false
    }

    private fun isPointInsideView(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val x = loc[0]
        val y = loc[1]
        return rawX >= x && rawX <= x + view.width && rawY >= y && rawY <= y + view.height
    }

    fun hidePopover() {
        val popover = binding.popoverCard
        if (popover.visibility == View.GONE && popoverTopOffsetApplied == 0f) return
        popover.visibility = View.GONE
        if (popoverTopOffsetApplied != 0f) {
            translationY += popoverTopOffsetApplied
            popoverTopOffsetApplied = 0f
        }
        placePopoverBelowPill()
    }

    fun setDockedMode(docked: Boolean) {
        if (isDockedMode == docked &&
            ((docked && binding.mainPillCard.radius == 0f) || (!docked && binding.mainPillCard.radius > 0f))
        ) {
            return
        }
        isDockedMode = docked
        hidePopover()
        translationX = 0f
        translationY = 0f

        if (docked) {
            binding.mainPillCard.layoutParams = binding.mainPillCard.layoutParams.apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
            }
            binding.mainPillCard.radius = 0f
            binding.mainPillCard.cardElevation = 0f
            binding.mainPillCard.strokeWidth = 0
            binding.mainPillCard.setCardBackgroundColor(ContextCompat.getColor(context, R.color.surface_card))

            binding.pillInnerRow.layoutParams = binding.pillInnerRow.layoutParams.apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = dp(50)
            }
            (binding.toolbarScroll.layoutParams as? LayoutParams)?.let { lp ->
                lp.width = 0
                lp.weight = 1f
                binding.toolbarScroll.layoutParams = lp
            }
            binding.dragHandle.setBackgroundResource(R.drawable.bg_drag_grip_docked)
            binding.dragHandle.contentDescription = "下拉分离悬浮工具栏"
        } else {
            binding.mainPillCard.layoutParams = binding.mainPillCard.layoutParams.apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            binding.mainPillCard.radius = dp(28).toFloat()
            binding.mainPillCard.cardElevation = dp(8).toFloat()
            binding.mainPillCard.strokeWidth = dp(1)
            binding.mainPillCard.setCardBackgroundColor(ContextCompat.getColor(context, R.color.toolbar_bg))

            binding.pillInnerRow.layoutParams = binding.pillInnerRow.layoutParams.apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                height = dp(54)
            }
            (binding.toolbarScroll.layoutParams as? LayoutParams)?.let { lp ->
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
                binding.toolbarScroll.layoutParams = lp
            }
            binding.dragHandle.setBackgroundResource(R.drawable.bg_drag_grip)
            binding.dragHandle.contentDescription = "拖动工具栏"
        }
        requestLayout()
    }

    fun finishDragDueToDock() {
        ignoreCurrentDragGesture = true
        binding.mainPillCard.alpha = 1f
        binding.dragHandle.parent?.requestDisallowInterceptTouchEvent(false)
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    fun applySavedPosition(centerXRatio: Float, topYRatio: Float) {
        if (isDockedMode) return
        val parentView = parent as? ViewGroup ?: return
        if (parentView.width <= 0 || parentView.height <= 0 || width <= 0 || height <= 0) {
            post { applySavedPosition(centerXRatio, topYRatio) }
            return
        }
        hidePopover()
        val pillW = if (binding.mainPillCard.width > 0) binding.mainPillCard.width else width
        val targetTx = centerXRatio.coerceIn(0f, 1f) * parentView.width - (left + pillW * 0.5f)
        val targetTy = topYRatio.coerceIn(0f, 1f) * parentView.height - top
        val (clampedTx, clampedTy) = clampTranslation(parentView, targetTx, targetTy)
        translationX = clampedTx
        translationY = clampedTy
    }

    private fun clampTranslation(parentView: ViewGroup, rawTx: Float, rawTy: Float): Pair<Float, Float> {
        val pillW = if (binding.mainPillCard.width > 0) binding.mainPillCard.width else width
        val pillH = if (binding.mainPillCard.height > 0) binding.mainPillCard.height else height
        val minTx = -left.toFloat()
        val maxTx = (parentView.width - left - pillW).toFloat()
        val clampedTx = if (minTx <= maxTx) rawTx.coerceIn(minTx, maxTx) else 0f

        // Allow top edge to travel all the way up to y = 0 (overlapping status bar if user desires)
        val minTy = -top.toFloat()
        val maxTy = (parentView.height - top - pillH).toFloat()
        val clampedTy = if (minTy <= maxTy) rawTy.coerceIn(minTy, maxTy) else 0f
        return clampedTx to clampedTy
    }

    private fun setupDragHandle() {
        binding.dragHandle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ignoreCurrentDragGesture = false
                    hidePopover()
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    dragStartRawX = event.rawX
                    dragStartRawY = event.rawY
                    dragStartTransX = translationX
                    dragStartTransY = translationY
                    if (!isDockedMode) {
                        binding.mainPillCard.alpha = 0.94f
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (ignoreCurrentDragGesture) return@setOnTouchListener true
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (isDockedMode) {
                        if (event.rawY - dragStartRawY > undockThresholdPx) {
                            listener?.onToolbarUndockRequested(event.rawX, event.rawY)
                            dragStartRawX = event.rawX
                            dragStartRawY = event.rawY
                            dragStartTransX = translationX
                            dragStartTransY = translationY
                            binding.mainPillCard.alpha = 0.94f
                        }
                        return@setOnTouchListener true
                    }
                    val parentView = parent as? ViewGroup
                    val rawTx = dragStartTransX + (event.rawX - dragStartRawX)
                    val rawTy = dragStartTransY + (event.rawY - dragStartRawY)
                    val (clampedTx, clampedTy) = if (parentView != null) {
                        clampTranslation(parentView, rawTx, rawTy)
                    } else {
                        rawTx to rawTy
                    }
                    translationX = clampedTx
                    translationY = clampedTy
                    listener?.onToolbarDragStateChanged(true, top + translationY)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    binding.mainPillCard.alpha = 1f
                    if (ignoreCurrentDragGesture) {
                        ignoreCurrentDragGesture = false
                        return@setOnTouchListener true
                    }
                    listener?.onToolbarDragStateChanged(false, top + translationY)
                    if (!isDockedMode) {
                        val parentView = parent as? ViewGroup
                        if (parentView != null && parentView.width > 0 && parentView.height > 0) {
                            val pillW = if (binding.mainPillCard.width > 0) binding.mainPillCard.width else width
                            val cxRatio = ((left + pillW * 0.5f + translationX) / parentView.width).coerceIn(0f, 1f)
                            val topYRatio = ((top + translationY) / parentView.height).coerceIn(0f, 1f)
                            listener?.onToolbarPositionChanged(cxRatio, topYRatio)
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun showPopover() {
        refreshPopover()
        val parentView = parent as? ViewGroup
        val pillH = if (binding.mainPillCard.height > 0) binding.mainPillCard.height else dp(54)
        val pillCenterY = top + pillH * 0.5f + translationY
        val placeAbove = !isDockedMode && parentView != null && pillCenterY > parentView.height * 0.52f

        val popover = binding.popoverCard
        if (placeAbove) {
            placePopoverAbovePill()
            popover.measure(
                MeasureSpec.makeMeasureSpec(dp(340), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            val offset = (popover.measuredHeight + dp(8)).toFloat()
            val prevTy = translationY
            translationY = (prevTy - offset).coerceAtLeast(-top.toFloat())
            popoverTopOffsetApplied = prevTy - translationY
        } else {
            popoverTopOffsetApplied = 0f
            placePopoverBelowPill()
        }
        popover.visibility = View.VISIBLE
    }

    private fun placePopoverAbovePill() {
        val root = binding.toolbarRoot
        val popover = binding.popoverCard
        if (root.indexOfChild(popover) != 0) {
            root.removeView(popover)
            root.addView(popover, 0)
        }
        (popover.layoutParams as? LayoutParams)?.let { lp ->
            lp.topMargin = 0
            lp.bottomMargin = dp(8)
            popover.layoutParams = lp
        }
    }

    private fun placePopoverBelowPill() {
        val root = binding.toolbarRoot
        val popover = binding.popoverCard
        if (root.indexOfChild(popover) != 1) {
            root.removeView(popover)
            root.addView(popover, 1)
        }
        (popover.layoutParams as? LayoutParams)?.let { lp ->
            lp.topMargin = dp(8)
            lp.bottomMargin = 0
            popover.layoutParams = lp
        }
    }

    private fun setupToolButtons() {
        binding.btnModeToggle.setOnClickListener {
            mode = if (mode == InteractionMode.ANNOTATE) InteractionMode.BROWSE else InteractionMode.ANNOTATE
            refreshUi()
            listener?.onModeChanged(mode)
        }

        val toolButtons = mapOf(
            ToolType.FOUNTAIN_PEN to binding.btnToolFountain,
            ToolType.BALLPOINT to binding.btnToolBallpoint,
            ToolType.HIGHLIGHTER to binding.btnToolHighlighter,
            ToolType.SHAPE to binding.btnToolShape,
            ToolType.ERASER to binding.btnToolEraser,
            ToolType.LASSO to binding.btnToolLasso
        )

        for ((tool, btn) in toolButtons) {
            btn.setOnClickListener {
                if (mode == InteractionMode.BROWSE) {
                    mode = InteractionMode.ANNOTATE
                    listener?.onModeChanged(mode)
                }
                if (brush.activeTool == tool && tool != ToolType.LASSO) {
                    if (binding.popoverCard.visibility == View.VISIBLE) {
                        hidePopover()
                    } else {
                        showPopover()
                    }
                } else {
                    val lastPen = if (tool == ToolType.FOUNTAIN_PEN || tool == ToolType.BALLPOINT ||
                        tool == ToolType.HIGHLIGHTER || tool == ToolType.SHAPE
                    ) tool else brush.lastPenTool
                    brush = brush.copy(activeTool = tool, lastPenTool = lastPen)
                    hidePopover()
                    refreshUi()
                    renderColorDots()
                    listener?.onBrushChanged(brush)
                }
            }
        }

        binding.btnUndo.setOnClickListener { listener?.onUndoClicked() }
        binding.btnRedo.setOnClickListener { listener?.onRedoClicked() }
        binding.btnHighlighterMask.setOnClickListener {
            highlighterMaskEnabled = !highlighterMaskEnabled
            refreshUi()
            listener?.onToggleHighlighterMaskClicked(highlighterMaskEnabled)
        }
        binding.btnToggleVisibility.setOnClickListener {
            inkVisible = !inkVisible
            refreshUi()
            listener?.onToggleVisibilityClicked(inkVisible)
        }
        binding.btnFindInPage.setOnClickListener {
            hidePopover()
            listener?.onFindInPageClicked()
        }
    }

    fun setFindActive(active: Boolean) {
        val tint = if (active) {
            ContextCompat.getColor(context, R.color.brand_primary)
        } else {
            ContextCompat.getColor(context, R.color.text_primary)
        }
        binding.btnFindInPage.setColorFilter(tint)
    }

    private fun setupPopoverControls() {
        binding.seekStrokeWidth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val valFloat = when (brush.activeTool) {
                    ToolType.HIGHLIGHTER -> 8f + progress * 0.6f
                    ToolType.ERASER -> 14f + progress * 1.2f
                    else -> 0.8f + progress * 0.3f
                }
                brush = when (brush.activeTool) {
                    ToolType.HIGHLIGHTER -> brush.copy(highlighterWidth = valFloat)
                    ToolType.ERASER -> brush.copy(eraserRadius = valFloat)
                    ToolType.SHAPE -> brush.copy(shapeWidth = valFloat)
                    else -> brush.copy(penWidth = valFloat)
                }
                binding.tvWidthValue.text = String.format("%.1f px", valFloat)
                listener?.onBrushChanged(brush)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.switchToolOption.setOnCheckedChangeListener { _, isChecked ->
            brush = when (brush.activeTool) {
                ToolType.FOUNTAIN_PEN -> brush.copy(pressureEnabled = isChecked)
                ToolType.HIGHLIGHTER -> brush.copy(highlighterStraightSnap = isChecked)
                else -> brush
            }
            listener?.onBrushChanged(brush)
        }

        val shapeButtons = mapOf(
            ShapeType.LINE to binding.btnShapeLine,
            ShapeType.ARROW to binding.btnShapeArrow,
            ShapeType.RECTANGLE to binding.btnShapeRect,
            ShapeType.OVAL to binding.btnShapeOval,
            ShapeType.DASHED_LINE to binding.btnShapeDashed
        )
        for ((shapeType, btn) in shapeButtons) {
            btn.setOnClickListener {
                brush = brush.copy(shapeType = shapeType)
                refreshPopover()
                listener?.onBrushChanged(brush)
            }
        }

        binding.btnEraserStroke.setOnClickListener {
            brush = brush.copy(eraserMode = EraserMode.STROKE)
            refreshPopover()
            listener?.onBrushChanged(brush)
        }
        binding.btnEraserPartial.setOnClickListener {
            brush = brush.copy(eraserMode = EraserMode.PARTIAL)
            refreshPopover()
            listener?.onBrushChanged(brush)
        }
    }

    private fun renderColorDots() {
        val container = binding.colorDotsContainer
        container.removeAllViews()
        val activeColor = when (brush.activeTool) {
            ToolType.HIGHLIGHTER -> brush.highlighterColor
            ToolType.SHAPE -> brush.shapeColor
            else -> brush.penColor
        }
        val sizePx = dp(24)
        val marginPx = dp(3)

        for (color in brush.quickColors) {
            val dot = View(context).apply {
                layoutParams = LayoutParams(sizePx, sizePx).apply {
                    marginStart = marginPx
                    marginEnd = marginPx
                }
                val isSelected = color == activeColor
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    setStroke(if (isSelected) dp(3) else dp(1), if (isSelected) Color.parseColor("#2563EB") else Color.parseColor("#CBD5E1"))
                }
                setOnClickListener {
                    applyColor(color)
                }
            }
            container.addView(dot)
        }

        val addColorBtn = ImageButton(context).apply {
            layoutParams = LayoutParams(dp(28), dp(28)).apply {
                marginStart = dp(2)
            }
            setImageResource(R.drawable.ic_add)
            setColorFilter(Color.parseColor("#475569"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E2E8F0"))
            }
            contentDescription = "自定义颜色"
            setOnClickListener {
                listener?.onRequestCustomColor(activeColor)
            }
        }
        container.addView(addColorBtn)
    }

    private fun applyColor(color: Int) {
        brush = when (brush.activeTool) {
            ToolType.HIGHLIGHTER -> brush.copy(highlighterColor = color)
            ToolType.SHAPE -> brush.copy(shapeColor = color)
            else -> brush.copy(penColor = color)
        }
        renderColorDots()
        listener?.onBrushChanged(brush)
    }

    private fun refreshUi() {
        binding.btnModeToggle.text = mode.displayName
        binding.btnModeToggle.setBackgroundColor(
            if (mode == InteractionMode.ANNOTATE) Color.parseColor("#DBEAFE") else Color.parseColor("#FEF3C7")
        )
        binding.btnModeToggle.setTextColor(
            if (mode == InteractionMode.ANNOTATE) Color.parseColor("#1E3A8A") else Color.parseColor("#92400E")
        )

        val map = mapOf(
            ToolType.FOUNTAIN_PEN to binding.btnToolFountain,
            ToolType.BALLPOINT to binding.btnToolBallpoint,
            ToolType.HIGHLIGHTER to binding.btnToolHighlighter,
            ToolType.SHAPE to binding.btnToolShape,
            ToolType.ERASER to binding.btnToolEraser,
            ToolType.LASSO to binding.btnToolLasso
        )

        for ((tool, btn) in map) {
            val selected = mode == InteractionMode.ANNOTATE && brush.activeTool == tool
            if (selected) {
                btn.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#DBEAFE"))
                }
                btn.setColorFilter(Color.parseColor("#2563EB"))
            } else {
                btn.setBackgroundResource(0)
                btn.setColorFilter(Color.parseColor("#334155"))
            }
        }

        if (highlighterMaskEnabled) {
            binding.btnHighlighterMask.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FEF3C7"))
            }
            binding.btnHighlighterMask.setColorFilter(Color.parseColor("#D97706"))
        } else {
            binding.btnHighlighterMask.setBackgroundResource(0)
            binding.btnHighlighterMask.setColorFilter(Color.parseColor("#334155"))
        }

        binding.btnToggleVisibility.setImageResource(
            if (inkVisible) R.drawable.ic_eye_on else R.drawable.ic_eye_off
        )
        refreshPopover()
    }

    private fun refreshPopover() {
        val tool = brush.activeTool
        val widthVal = when (tool) {
            ToolType.HIGHLIGHTER -> brush.highlighterWidth
            ToolType.ERASER -> brush.eraserRadius
            ToolType.SHAPE -> brush.shapeWidth
            else -> brush.penWidth
        }
        binding.tvPopoverTitle.text = when (tool) {
            ToolType.FOUNTAIN_PEN -> "钢笔（再次点击收起）"
            ToolType.BALLPOINT -> "圆珠笔（再次点击收起）"
            ToolType.HIGHLIGHTER -> "荧光笔（再次点击收起）"
            ToolType.SHAPE -> "图形笔（再次点击收起）"
            ToolType.ERASER -> "橡皮擦（再次点击收起）"
            ToolType.LASSO -> "套索工具"
        }
        binding.tvWidthValue.text = String.format("%.1f px", widthVal)
        binding.seekStrokeWidth.progress = when (tool) {
            ToolType.HIGHLIGHTER -> ((widthVal - 8f) / 0.6f).toInt().coerceIn(0, 40)
            ToolType.ERASER -> ((widthVal - 14f) / 1.2f).toInt().coerceIn(0, 40)
            else -> ((widthVal - 0.8f) / 0.3f).toInt().coerceIn(0, 40)
        }

        binding.rowOptionSwitch.visibility = if (tool == ToolType.FOUNTAIN_PEN || tool == ToolType.HIGHLIGHTER) {
            View.VISIBLE
        } else {
            View.GONE
        }
        if (tool == ToolType.FOUNTAIN_PEN) {
            binding.tvOptionSwitchLabel.text = "启用压感与倾斜笔锋"
            binding.switchToolOption.isChecked = brush.pressureEnabled
        } else if (tool == ToolType.HIGHLIGHTER) {
            binding.tvOptionSwitchLabel.text = "荧光笔自动拉直"
            binding.switchToolOption.isChecked = brush.highlighterStraightSnap
        }

        binding.rowShapeSelector.visibility = if (tool == ToolType.SHAPE) View.VISIBLE else View.GONE
        if (tool == ToolType.SHAPE) {
            val shapeButtons = mapOf(
                ShapeType.LINE to binding.btnShapeLine,
                ShapeType.ARROW to binding.btnShapeArrow,
                ShapeType.RECTANGLE to binding.btnShapeRect,
                ShapeType.OVAL to binding.btnShapeOval,
                ShapeType.DASHED_LINE to binding.btnShapeDashed
            )
            for ((st, btn) in shapeButtons) {
                val active = st == brush.shapeType
                btn.setTextColor(Color.parseColor(if (active) "#2563EB" else "#475569"))
            }
        }

        binding.rowEraserSelector.visibility = if (tool == ToolType.ERASER) View.VISIBLE else View.GONE
        if (tool == ToolType.ERASER) {
            binding.btnEraserStroke.setBackgroundColor(
                Color.parseColor(if (brush.eraserMode == EraserMode.STROKE) "#DBEAFE" else "#00000000")
            )
            binding.btnEraserPartial.setBackgroundColor(
                Color.parseColor(if (brush.eraserMode == EraserMode.PARTIAL) "#DBEAFE" else "#00000000")
            )
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
