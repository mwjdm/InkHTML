package com.inkhtml.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.inkhtml.app.R
import com.inkhtml.app.databinding.DialogExportBinding
import com.inkhtml.app.databinding.DialogLayersBinding
import com.inkhtml.app.databinding.DialogStylusSettingsBinding
import com.inkhtml.app.ink.StylusButtonHandler
import com.inkhtml.app.model.DoubleTapAction
import com.inkhtml.app.model.InkDocument
import com.inkhtml.app.model.InkLayer
import com.inkhtml.app.model.PalmSensitivity
import com.inkhtml.app.model.StylusConfig
import java.util.UUID

object Dialogs {

    fun showColorPickerDialog(
        context: Context,
        initialColor: Int,
        onColorPicked: (Int) -> Unit
    ) {
        val palette = listOf(
            "#0F172A", "#1E293B", "#475569", "#DC2626", "#EA580C", "#D97706",
            "#FACC15", "#16A34A", "#0D9488", "#0284C7", "#2563EB", "#4F46E5",
            "#9333EA", "#DB2777", "#BE123C", "#78350F", "#34D399", "#38BDF8"
        ).map { Color.parseColor(it) }

        val grid = GridLayout(context).apply {
            columnCount = 6
            val pad = (18 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val size = (44 * context.resources.displayMetrics.density).toInt()
        val margin = (6 * context.resources.displayMetrics.density).toInt()

        lateinit var dialog: AlertDialog
        for (color in palette) {
            val view = View(context).apply {
                layoutParams = GridLayout.LayoutParams().apply {
                    width = size
                    height = size
                    setMargins(margin, margin, margin, margin)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    if (color == initialColor) {
                        setStroke((3 * context.resources.displayMetrics.density).toInt(), Color.parseColor("#2563EB"))
                    }
                }
                setOnClickListener {
                    onColorPicked(color)
                    dialog.dismiss()
                }
            }
            grid.addView(view)
        }

        dialog = AlertDialog.Builder(context)
            .setTitle("选择颜色")
            .setView(grid)
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
    }

    fun showStylusSettingsDialog(
        context: Context,
        current: StylusConfig,
        stylusButtonHandler: StylusButtonHandler?,
        onSaved: (StylusConfig) -> Unit
    ) {
        val binding = DialogStylusSettingsBinding.inflate(LayoutInflater.from(context))
        var working = current
        var learningMode = false

        fun refreshPen() {
            working = working.copy(
                penStability = binding.seekPenStability.progress,
                penSmoothing = binding.seekPenSmoothing.progress,
                penSensitivity = binding.seekPenSensitivity.progress
            )
            binding.tvPenStability.text = "防抖强度  ${working.penStability}     跟手 → 稳定"
            binding.tvPenSmoothing.text = "线条平滑  ${working.penSmoothing}     锐利 → 圆润"
            binding.tvPenSensitivity.text = "钢笔压感  ${working.penSensitivity}     重按 → 轻触"
            binding.penPreview.retune(working)
        }
        fun setPenLevels(config: StylusConfig) {
            binding.seekPenStability.progress = config.penStability
            binding.seekPenSmoothing.progress = config.penSmoothing
            binding.seekPenSensitivity.progress = config.penSensitivity
            refreshPen()
        }
        setPenLevels(current)
        val penListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) refreshPen()
            }
            override fun onStartTrackingTouch(bar: SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        }
        binding.seekPenStability.setOnSeekBarChangeListener(penListener)
        binding.seekPenSmoothing.setOnSeekBarChangeListener(penListener)
        binding.seekPenSensitivity.setOnSeekBarChangeListener(penListener)
        binding.btnResetPen.setOnClickListener { setPenLevels(StylusConfig()) }
        binding.btnClearPenPreview.setOnClickListener { binding.penPreview.clearPad() }

        when (current.doubleTapAction) {
            DoubleTapAction.TOGGLE_PEN_ERASER -> binding.rbTogglePenEraser.isChecked = true
            DoubleTapAction.CYCLE_TOOLS -> binding.rbCycleTools.isChecked = true
            DoubleTapAction.TOGGLE_BROWSE_MODE -> binding.rbToggleBrowse.isChecked = true
            DoubleTapAction.UNDO -> binding.rbUndo.isChecked = true
        }

        when (current.palmSensitivity) {
            PalmSensitivity.OFF -> binding.rbPalmOff.isChecked = true
            PalmSensitivity.LOW -> binding.rbPalmLow.isChecked = true
            PalmSensitivity.MEDIUM -> binding.rbPalmMed.isChecked = true
            PalmSensitivity.HIGH -> binding.rbPalmHigh.isChecked = true
        }

        binding.seekCooldown.progress = current.palmCooldownMs.toInt().coerceIn(0, 800)
        binding.tvCooldownLabel.text = "抬笔防误触冷却时间：${current.palmCooldownMs} ms"
        binding.seekCooldown.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvCooldownLabel.text = "抬笔防误触冷却时间：$progress ms"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.switchHoverCursor.isChecked = current.showHoverCursor
        binding.switchAutoAnchor.isChecked = current.autoDomAnchor
        binding.switchShowAnchorFrames.isChecked = current.showAnchorFrames

        val initThreshold = current.anchorFrameRevealStrokeCount.coerceIn(1, 20)
        binding.seekAnchorFrameThreshold.progress = initThreshold - 1
        binding.tvAnchorFrameThresholdLabel.text = "同一区域连续书写超过 $initThreshold 笔后渐显拓展蓝框"
        binding.seekAnchorFrameThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val count = (progress + 1).coerceIn(1, 20)
                binding.tvAnchorFrameThresholdLabel.text = "同一区域连续书写超过 $count 笔后渐显拓展蓝框"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        fun updateAnchorFrameThresholdState(enabled: Boolean) {
            binding.seekAnchorFrameThreshold.isEnabled = enabled
            binding.layoutAnchorFrameThreshold.alpha = if (enabled) 1f else 0.45f
        }
        updateAnchorFrameThresholdState(current.showAnchorFrames)
        binding.switchShowAnchorFrames.setOnCheckedChangeListener { _, isChecked ->
            updateAnchorFrameThresholdState(isChecked)
        }

        binding.switchAutoReturnEmptyErase.isChecked = current.autoReturnFromEmptyErase
        binding.switchAllowFinger.isChecked = current.allowFingerDraw
        binding.switchHaptic.isChecked = current.hapticFeedback
        binding.switchDesktopUa.isChecked = current.desktopUserAgent

        fun refreshLearnedLabel() {
            binding.tvLearnedKeyStatus.text = if (working.customDoubleTapKeyCode > 0 || working.customDoubleTapScanCode > 0) {
                "已绑定自定义键码：keyCode=${working.customDoubleTapKeyCode}, scanCode=${working.customDoubleTapScanCode}"
            } else {
                "当前自定义键码：未绑定（已内置 Android 标准笔键与常见 ColorOS 广播）"
            }
        }
        refreshLearnedLabel()

        val logLines = ArrayDeque<String>()
        val diagListener = object : StylusButtonHandler.DiagnosticListener {
            override fun onRawEvent(summary: String, keyCode: Int?, scanCode: Int?) {
                binding.root.post {
                    logLines.addFirst(summary)
                    while (logLines.size > 5) logLines.removeLast()
                    binding.tvKeyEventLog.text = logLines.joinToString("\n")
                    if (learningMode && keyCode != null && keyCode > 0) {
                        learningMode = false
                        working = working.copy(
                            customDoubleTapKeyCode = keyCode,
                            customDoubleTapScanCode = scanCode ?: -1
                        )
                        binding.btnLearnDoubleTap.text = "点击后双击笔杆学习"
                        refreshLearnedLabel()
                    }
                }
            }
        }
        stylusButtonHandler?.diagnosticListener = diagListener

        binding.btnLearnDoubleTap.setOnClickListener {
            learningMode = !learningMode
            binding.btnLearnDoubleTap.text = if (learningMode) "正在监听…请现在双击笔杆" else "点击后双击笔杆学习"
        }

        binding.btnClearLearnedKey.setOnClickListener {
            working = working.copy(customDoubleTapKeyCode = -1, customDoubleTapScanCode = -1)
            refreshLearnedLabel()
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("手写笔与防误触设置")
            .setView(binding.root)
            .setPositiveButton("保存") { _, _ ->
                val doubleTap = when (binding.rgDoubleTapAction.checkedRadioButtonId) {
                    R.id.rbCycleTools -> DoubleTapAction.CYCLE_TOOLS
                    R.id.rbToggleBrowse -> DoubleTapAction.TOGGLE_BROWSE_MODE
                    R.id.rbUndo -> DoubleTapAction.UNDO
                    else -> DoubleTapAction.TOGGLE_PEN_ERASER
                }
                val palm = when (binding.rgPalmSensitivity.checkedRadioButtonId) {
                    R.id.rbPalmOff -> PalmSensitivity.OFF
                    R.id.rbPalmLow -> PalmSensitivity.LOW
                    R.id.rbPalmHigh -> PalmSensitivity.HIGH
                    else -> PalmSensitivity.MEDIUM
                }
                val updated = working.copy(
                    doubleTapAction = doubleTap,
                    palmSensitivity = palm,
                    palmCooldownMs = binding.seekCooldown.progress.toLong(),
                    showHoverCursor = binding.switchHoverCursor.isChecked,
                    autoDomAnchor = binding.switchAutoAnchor.isChecked,
                    showAnchorFrames = binding.switchShowAnchorFrames.isChecked,
                    anchorFrameRevealStrokeCount = (binding.seekAnchorFrameThreshold.progress + 1).coerceIn(1, 20),
                    autoReturnFromEmptyErase = binding.switchAutoReturnEmptyErase.isChecked,
                    allowFingerDraw = binding.switchAllowFinger.isChecked,
                    hapticFeedback = binding.switchHaptic.isChecked,
                    desktopUserAgent = binding.switchDesktopUa.isChecked
                )
                onSaved(updated)
            }
            .setNegativeButton("取消", null)
            .create()

        dialog.setOnDismissListener {
            if (stylusButtonHandler?.diagnosticListener === diagListener) {
                stylusButtonHandler.diagnosticListener = null
            }
        }
        dialog.show()
    }

    fun showLayerManagerDialog(
        context: Context,
        doc: InkDocument,
        currentRouteHash: String,
        onClearActiveLayer: () -> Unit = {},
        onUpdated: (InkDocument) -> Unit
    ) {
        val binding = DialogLayersBinding.inflate(LayoutInflater.from(context))
        var workingDoc = doc
        binding.switchAutoSwitchByHash.isChecked = workingDoc.autoSwitchLayerByHash
        binding.switchAutoSwitchByHash.setOnCheckedChangeListener { _, checked ->
            workingDoc = workingDoc.copy(autoSwitchLayerByHash = checked)
            onUpdated(workingDoc)
        }

        lateinit var adapter: LayerAdapter
        adapter = LayerAdapter(
            layers = workingDoc.layers,
            activeLayerIdProvider = { workingDoc.activeLayerId },
            onSelect = { layer ->
                workingDoc = workingDoc.copy(activeLayerId = layer.id)
                adapter.notifyDataSetChanged()
                onUpdated(workingDoc)
            },
            onToggleVisible = { index ->
                val target = workingDoc.layers[index]
                workingDoc.layers[index] = target.copy(visible = !target.visible)
                adapter.notifyItemChanged(index)
                onUpdated(workingDoc)
            },
            onRename = { index ->
                val target = workingDoc.layers[index]
                val input = EditText(context).apply { setText(target.name) }
                AlertDialog.Builder(context)
                    .setTitle("重命名图层")
                    .setView(input)
                    .setPositiveButton("确定") { _, _ ->
                        val name = input.text.toString().trim()
                        if (name.isNotEmpty()) {
                            workingDoc.layers[index] = target.copy(name = name)
                            adapter.notifyItemChanged(index)
                            onUpdated(workingDoc)
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            },
            onDelete = { index ->
                if (workingDoc.layers.size <= 1) return@LayerAdapter
                val removed = workingDoc.layers.removeAt(index)
                if (workingDoc.activeLayerId == removed.id) {
                    workingDoc = workingDoc.copy(activeLayerId = workingDoc.layers.first().id)
                }
                adapter.notifyDataSetChanged()
                onUpdated(workingDoc)
            }
        )

        binding.rvLayers.layoutManager = LinearLayoutManager(context)
        binding.rvLayers.adapter = adapter

        binding.btnAddLayer.setOnClickListener {
            val input = EditText(context).apply {
                hint = "例如：第3章错题 / 课堂草稿"
            }
            AlertDialog.Builder(context)
                .setTitle("新建图层")
                .setView(input)
                .setPositiveButton("创建") { _, _ ->
                    val name = input.text.toString().trim().ifEmpty { "图层 ${workingDoc.layers.size + 1}" }
                    val newLayer = InkLayer(
                        id = "layer_${UUID.randomUUID().toString().take(8)}",
                        name = name,
                        routeHash = currentRouteHash.takeIf { it.isNotBlank() }
                    )
                    workingDoc.layers.add(newLayer)
                    workingDoc = workingDoc.copy(activeLayerId = newLayer.id)
                    adapter.notifyDataSetChanged()
                    onUpdated(workingDoc)
                }
                .setNegativeButton("取消", null)
                .show()
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("图层管理")
            .setView(binding.root)
            .setPositiveButton("完成", null)
            .create()

        binding.btnClearCurrentLayer.setOnClickListener {
            dialog.dismiss()
            onClearActiveLayer()
        }

        dialog.show()
    }

    fun showExportDialog(
        context: Context,
        onExportHtml: () -> Unit,
        onExportPdf: () -> Unit,
        onExportPng: () -> Unit,
        onExportJson: () -> Unit,
        onImportJson: () -> Unit
    ) {
        val binding = DialogExportBinding.inflate(LayoutInflater.from(context))
        val dialog = AlertDialog.Builder(context)
            .setTitle("导出与分享笔记")
            .setView(binding.root)
            .setNegativeButton("关闭", null)
            .create()

        binding.btnExportHtml.setOnClickListener { dialog.dismiss(); onExportHtml() }
        binding.btnExportPdf.setOnClickListener { dialog.dismiss(); onExportPdf() }
        binding.btnExportPng.setOnClickListener { dialog.dismiss(); onExportPng() }
        binding.btnExportNoteJson.setOnClickListener { dialog.dismiss(); onExportJson() }
        binding.btnImportNoteJson.setOnClickListener { dialog.dismiss(); onImportJson() }

        dialog.show()
    }

    private class LayerAdapter(
        private val layers: List<InkLayer>,
        private val activeLayerIdProvider: () -> String,
        private val onSelect: (InkLayer) -> Unit,
        private val onToggleVisible: (Int) -> Unit,
        private val onRename: (Int) -> Unit,
        private val onDelete: (Int) -> Unit
    ) : RecyclerView.Adapter<LayerAdapter.Holder>() {

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val rbActive: RadioButton = view.findViewById(R.id.rbActiveLayer)
            val tvName: TextView = view.findViewById(R.id.tvLayerName)
            val tvMeta: TextView = view.findViewById(R.id.tvLayerMeta)
            val btnVis: ImageButton = view.findViewById(R.id.btnLayerVis)
            val btnDelete: ImageButton = view.findViewById(R.id.btnLayerDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_layer, parent, false)
            return Holder(v)
        }

        override fun getItemCount(): Int = layers.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val layer = layers[position]
            val active = layer.id == activeLayerIdProvider()
            holder.rbActive.isChecked = active
            holder.tvName.text = layer.name
            val hashHint = if (!layer.routeHash.isNullOrBlank()) " · ${layer.routeHash}" else ""
            holder.tvMeta.text = "${layer.strokes.size} 笔$hashHint"
            holder.btnVis.setImageResource(if (layer.visible) R.drawable.ic_eye_on else R.drawable.ic_eye_off)
            holder.btnDelete.visibility = if (layers.size > 1) View.VISIBLE else View.INVISIBLE

            holder.itemView.setOnClickListener { onSelect(layer) }
            holder.rbActive.setOnClickListener { onSelect(layer) }
            holder.itemView.setOnLongClickListener {
                onRename(holder.bindingAdapterPosition)
                true
            }
            holder.btnVis.setOnClickListener { onToggleVisible(holder.bindingAdapterPosition) }
            holder.btnDelete.setOnClickListener { onDelete(holder.bindingAdapterPosition) }
        }
    }
}
