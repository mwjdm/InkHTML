package com.inkhtml.app.ink

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.inkhtml.app.model.StylusConfig

/**
 * Handles stylus double-tap / barrel button events across standard Android stylus APIs,
 * ColorOS / OPPO Pencil broadcasts or custom keycodes, and provides live diagnostic events
 * so users on OPPO Pad 3 Pro can inspect and learn custom keycodes in one tap.
 */
class StylusButtonHandler(
    private val onDoubleTapTriggered: (source: String) -> Unit
) {

    interface DiagnosticListener {
        fun onRawEvent(summary: String, keyCode: Int?, scanCode: Int?)
    }

    var config: StylusConfig = StylusConfig()
    var diagnosticListener: DiagnosticListener? = null

    private var lastTriggerAtMs = 0L
    private var previousButtonState = 0
    private var receiverRegistered = false
    private val registeredReceivers = mutableListOf<BroadcastReceiver>()

    fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val scanCode = event.scanCode
        val isStylusOrCustom = isRecognizedStylusKey(keyCode, scanCode)

        if (event.action == KeyEvent.ACTION_DOWN || isStylusOrCustom) {
            val label = KeyEvent.keyCodeToString(keyCode)
            diagnosticListener?.onRawEvent(
                summary = "Key[${event.action}] $label (key=$keyCode, scan=$scanCode, dev=${event.device?.name ?: "?"})",
                keyCode = keyCode,
                scanCode = scanCode
            )
        }

        if (isStylusOrCustom) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                triggerDebounced("KeyCode:$keyCode")
            }
            return true
        }
        return false
    }

    fun onMotionEvent(event: MotionEvent): Boolean {
        val toolType = if (event.pointerCount > 0) event.getToolType(0) else MotionEvent.TOOL_TYPE_UNKNOWN
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        if (!isStylus) return false

        val action = event.actionMasked
        val buttonState = event.buttonState

        if (action == MotionEvent.ACTION_BUTTON_PRESS) {
            val actionBtn = event.actionButton
            diagnosticListener?.onRawEvent(
                summary = "Motion[ACTION_BUTTON_PRESS] actionBtn=$actionBtn state=$buttonState",
                keyCode = null,
                scanCode = null
            )
            if (actionBtn == MotionEvent.BUTTON_STYLUS_PRIMARY ||
                actionBtn == MotionEvent.BUTTON_STYLUS_SECONDARY
            ) {
                triggerDebounced("MotionActionButton:$actionBtn")
                previousButtonState = buttonState
                return true
            }
        }

        val newlyPressed = buttonState and previousButtonState.inv()
        previousButtonState = buttonState
        if ((newlyPressed and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0) {
            diagnosticListener?.onRawEvent(
                summary = "Motion[ButtonStateTransition] new=$newlyPressed",
                keyCode = null,
                scanCode = null
            )
            triggerDebounced("MotionButtonState:$newlyPressed")
            return true
        }
        return false
    }

    fun isPencilScrollMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL) return false
        val toolType = if (event.pointerCount > 0) event.getToolType(0) else MotionEvent.TOOL_TYPE_UNKNOWN
        return isPencilInputDevice(event.device) ||
            toolType == MotionEvent.TOOL_TYPE_STYLUS ||
            toolType == MotionEvent.TOOL_TYPE_ERASER ||
            event.isFromSource(InputDevice.SOURCE_STYLUS)
    }

    fun isPencilNavigationKeyEvent(event: KeyEvent): Boolean {
        if (!isPencilInputDevice(event.device)) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_MOVE_HOME,
            KeyEvent.KEYCODE_MOVE_END -> true
            else -> false
        }
    }

    private fun isPencilInputDevice(device: InputDevice?): Boolean {
        val name = device?.name?.lowercase().orEmpty()
        return name.contains("pencil") || name.contains("stylus") || name.contains("pen")
    }

    fun registerVendorReceivers(context: Context) {
        if (receiverRegistered) return
        receiverRegistered = true

        val doubleClickActions = listOf(
            "com.oplus.ipemanager.action.PENCIL_DOUBLE_CLICK",
            "com.oplus.pencil.DOUBLE_CLICK",
            "com.oppo.pencil.DOUBLE_CLICK",
            "oplus.intent.action.PENCIL_DOUBLE_CLICK",
            "com.heytap.pencil.DOUBLE_CLICK",
            "com.oplus.stylus.DOUBLE_TAP"
        )
        for (action in doubleClickActions) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val extrasSummary = intent?.extras?.keySet()?.joinToString(", ") { k ->
                        "$k=${intent.extras?.get(k)}"
                    }.orEmpty()
                    Log.i(TAG, "Received double-tap broadcast: ${intent?.action} extras=[$extrasSummary]")
                    diagnosticListener?.onRawEvent(
                        summary = "Broadcast[${intent?.action}] $extrasSummary".trim(),
                        keyCode = null,
                        scanCode = null
                    )
                    triggerDebounced("Broadcast:${intent?.action}")
                }
            }
            registerExportedReceiver(context, receiver, action)
        }

        val diagnosticOnlyActions = listOf(
            "com.oplus.ipemanager.action.PENCIL_SINGLE_CLICK",
            "com.oplus.ipemanager.action.STYLUS_BUTTON_STATE_CHANGED"
        )
        for (action in diagnosticOnlyActions) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val extrasSummary = intent?.extras?.keySet()?.joinToString(", ") { k ->
                        "$k=${intent.extras?.get(k)}"
                    }.orEmpty()
                    Log.i(TAG, "Diagnostic broadcast: ${intent?.action} extras=[$extrasSummary]")
                    diagnosticListener?.onRawEvent(
                        summary = "DiagBroadcast[${intent?.action}] $extrasSummary".trim(),
                        keyCode = null,
                        scanCode = null
                    )
                }
            }
            registerExportedReceiver(context, receiver, action)
        }
    }

    private fun registerExportedReceiver(
        context: Context,
        receiver: BroadcastReceiver,
        action: String
    ) {
        runCatching {
            val filter = IntentFilter(action)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
            registeredReceivers.add(receiver)
        }
    }

    fun unregisterVendorReceivers(context: Context) {
        if (!receiverRegistered) return
        for (receiver in registeredReceivers) {
            runCatching { context.unregisterReceiver(receiver) }
        }
        registeredReceivers.clear()
        receiverRegistered = false
    }

    private fun isRecognizedStylusKey(keyCode: Int, scanCode: Int): Boolean {
        if (config.customDoubleTapKeyCode > 0 && keyCode == config.customDoubleTapKeyCode) return true
        if (config.customDoubleTapScanCode > 0 && scanCode == config.customDoubleTapScanCode) return true

        // Android 14+ (API 34) stylus button keycodes: 308..311
        // F13..F24 on Android: 335..346 (API 35+) and legacy 290..296
        return keyCode == 308 || // KEYCODE_STYLUS_BUTTON_PRIMARY
            keyCode == 309 ||    // KEYCODE_STYLUS_BUTTON_SECONDARY
            keyCode == 310 ||    // KEYCODE_STYLUS_BUTTON_TERTIARY
            keyCode == 311 ||    // KEYCODE_STYLUS_BUTTON_TAIL
            keyCode in KEYCODE_F18..KEYCODE_F24 ||
            keyCode in KEYCODE_F13_API35..KEYCODE_F24_API35
    }

    private fun triggerDebounced(source: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastTriggerAtMs < DEBOUNCE_MS) return
        lastTriggerAtMs = now
        Log.i(TAG, "Double-tap triggered from $source")
        onDoubleTapTriggered(source)
    }

    companion object {
        private const val TAG = "InkStylus"
        private const val DEBOUNCE_MS = 300L
        private const val KEYCODE_F18 = 290
        private const val KEYCODE_F24 = 296
        private const val KEYCODE_F13_API35 = 335
        private const val KEYCODE_F24_API35 = 346
    }
}
