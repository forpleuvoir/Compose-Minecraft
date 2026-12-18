package moe.forpleuvoir.compose_minecraft.platform.textinput
import moe.forpleuvoir.compose_minecraft.mc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.text.input.EditCommand
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.ImeOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PlatformTextInputService
import androidx.compose.ui.text.input.TextFieldValue
import moe.forpleuvoir.compose_minecraft.platform.textinput.imblocker.IMBlockerCompat
import moe.forpleuvoir.compose_minecraft.platform.textinput.imblocker.IMBlockerFocusSession
import net.minecraft.client.input.PreeditEvent
import kotlin.math.roundToInt

/**
 * 管理文本输入会话、预编辑浮层与系统候选窗位置。
 * 预编辑串独立于编辑缓冲区，只有 charTyped 提交的字符经过文本框的正常输入路径。
 */
@Suppress("DEPRECATION") // PlatformTextInputService 官方已废弃(改用 PlatformTextInputModifierNode),移植兼容层仍在使用
open class MinecraftTextInputService : PlatformTextInputService {

    // ── 会话绑定 ──

    /** 新版 API 会话(BasicTextField(state))经自定义 PlatformContext.startInputMethod 绑定 */
    private var request: PlatformTextInputMethodRequest? = null

    private var imeOptions: ImeOptions? = null

    internal var preedit by mutableStateOf<PreeditEvent?>(null)
        private set
    internal var preeditAnchor by mutableStateOf<Rect?>(null)
        private set
    internal var preeditBounds: Rect? = null

    /** 候选窗锚点(旧版 API 经 [notifyFocusedRect] 缓存;新版直接读 request.focusedRectInRoot) */
    private var focusedRect: Rect? = null

    /** 最近一次交由 IME 的光标矩形,供 [syncImePosition] 逐帧去重 */
    private var syncedRect: Rect? = null

    /** IMBlocker 焦点登记句柄;仅在 IMBlocker 已加载且当前会话经新版 API 建立时非 null */
    private var imBlockerSession: IMBlockerFocusSession? = null

    private val textInputManager get() = mc.textInputManager()

    /** 组合期间，编辑和选词键交给输入法处理。 */
    val isComposing: Boolean
        get() = preedit != null

    // ── 会话生命周期 ──

    override fun startInput(
        value: TextFieldValue,
        imeOptions: ImeOptions,
        onEditCommand: (List<EditCommand>) -> Unit,
        onImeActionPerformed: (ImeAction) -> Unit,
    ) {
        request = null
        beginSession(imeOptions)
    }

    private fun beginSession(options: ImeOptions) {
        clearPreedit()
        imeOptions = options
        focusedRect = null
        syncedRect = null
        textInputManager.startTextInput(this)
    }

    override fun startInput() {
        textInputManager.startTextInput(this)
    }

    override fun stopInput() {
        clearPreedit()
        imeOptions = null
        textInputManager.stopTextInput(this)
        imBlockerSession?.close()
        imBlockerSession = null
        request = null
        focusedRect = null
        syncedRect = null
    }

    override fun showSoftwareKeyboard() {
        textInputManager.startTextInput(this)
    }

    override fun hideSoftwareKeyboard() {
        clearPreedit()
        textInputManager.stopTextInput(this)
    }

    override fun updateState(oldValue: TextFieldValue?, newValue: TextFieldValue) = Unit

    // ── 候选窗跟随 ──

    override fun notifyFocusedRect(rect: Rect) {
        focusedRect = rect
        syncImePosition()
    }

    /** IMBlocker 可能接管预编辑回调，光标位置仍需独立地逐帧跟踪。 */
    fun syncImePosition() {
        val caret = currentFocusedRect()
        if (isComposing && !isPassword) preeditAnchor = caret
        if (caret == null) return
        // 系统候选窗应避开输入行和实际测量出的预编辑框，包括自定义的内边距。
        val bounds = preeditBounds
        val area = if (bounds == null) caret else Rect(
            bounds.left, minOf(caret.top, bounds.top),
            bounds.right, maxOf(caret.bottom, bounds.bottom),
        )
        if (area == syncedRect) return
        updateTextInputArea(area)
    }

    fun bindRequest(newRequest: PlatformTextInputMethodRequest) {
        request = newRequest
        beginSession(newRequest.imeOptions)
        // 换绑请求时旧会话必须先注销, 否则失效候选会留在 IMBlocker 的焦点表里
        imBlockerSession?.close()
        imBlockerSession = IMBlockerCompat.requestTextInputFocus(newRequest)
    }

    fun unbindRequest(newRequest: PlatformTextInputMethodRequest) {
        if (request === newRequest) {
            stopInput()
        }
    }

    private val isPassword: Boolean
        get() = imeOptions?.keyboardType == KeyboardType.Password ||
            imeOptions?.keyboardType == KeyboardType.NumberPassword

    /** SDL 的空事件可在提交前或提交后到达，两种顺序都只影响浮层。 */
    fun onPreeditChanged(event: PreeditEvent?) {
        if (event == null || event.fullText().isEmpty() || imeOptions == null) {
            clearPreedit()
            return
        }
        preedit = event
        // 密码字段仍由输入法消费组合键，禁止将内容交给外部呈现层。
        if (!isPassword) {
            preeditAnchor = currentFocusedRect()
        }
    }

    private fun clearPreedit() {
        preedit = null
        preeditAnchor = null
        preeditBounds = null
    }

    fun onCharTyped(codePoint: Int) {
        if (Character.isValidCodePoint(codePoint)) clearPreedit()
        // IMBlocker 的焦点探测也用字符回调:字符落到 Compose 即证明本候选才是真焦点
        IMBlockerCompat.onCharTyped()
    }

    /**
     * IMBlocker: 输入事件到达时按需重登记焦点候选。
     *
     * 文本框在屏幕打开时就已自动聚焦的情况下, 之后点击它不会再触发 [bindRequest]
     * (Compose 侧焦点没变化), 若候选已被 IMBlocker 的换屏逻辑清掉就没人登记回来 ——
     * 表现为"第一次点击文本框不出输入法"。
     */
    fun refreshImBlockerFocus() {
        IMBlockerCompat.refreshFocus()
    }

    // ── 内部 ──

    /** 当前会话的光标矩形(新版 API 现读现取,旧版 API 取 [notifyFocusedRect] 缓存) */
    private fun currentFocusedRect(): Rect? =
        request?.focusedRectInRoot?.invoke() ?: focusedRect

    /** MC 会将 GUI 单位乘回 guiScale，根坐标为物理像素，需先除以 guiScale。 */
    private fun updateTextInputArea(rect: Rect) {
        syncedRect = rect
        val scale = mc.window.guiScale.toFloat().coerceAtLeast(1f)
        textInputManager.setTextInputArea(
            (rect.left / scale).roundToInt(),
            (rect.top / scale).roundToInt(),
            (rect.right / scale).roundToInt(),
            (rect.bottom / scale).roundToInt(),
        )
        // IMBlocker: 光标区变化后同步候选窗位置(装了 IMBlocker 时原生 setTextInputArea 被其
        // mixin 取消,位置完全由这次重算决定)
        IMBlockerCompat.updateCaretPosition()
    }
}
