package moe.forpleuvoir.compose_minecraft.platform.textinput

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.scene.ComposeSceneFocusManager
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

/** 预编辑框的内容。caretPosition 是 UTF-16 偏移，焦点和按键始终由原文本框持有。 */
fun interface ImePreeditRepresentation {
    @Composable
    fun Representation(text: String, caretPosition: Int)
}

/**
 * 在文本框外提供此 Local 可替换预编辑框，也可通过 CompositionLocalRegistry 全局提供。
 * 自定义容器可复用 [ImePreeditText] 绘制文字和光标。
 */
val LocalImePreeditRepresentation = compositionLocalOf {
    ImePreeditRepresentation { text, caretPosition ->
        ImePreeditText(
            text, caretPosition,
            Modifier.background(Color(0xFF202020)).padding(horizontal = 6.dp, vertical = 3.dp),
        )
    }
}

/** 只读的预编辑文本。光标位置由同一次文本排版结果确定。 */
@Composable
fun ImePreeditText(
    text: String,
    caretPosition: Int,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle(color = Color.White),
    cursorColor: Color = Color.White,
) {
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    BasicText(
        text = text,
        style = style,
        onTextLayout = { layout = it },
        modifier = modifier.drawBehind {
            val cursor = layout?.getCursorRect(caretPosition.coerceIn(0, text.length)) ?: return@drawBehind
            drawLine(
                cursorColor,
                Offset(cursor.left, cursor.top),
                Offset(cursor.left, cursor.bottom),
                strokeWidth = 1.dp.toPx(),
            )
        },
    )
}

@Composable
internal fun ImePreeditHost(service: MinecraftTextInputService, focusManager: ComposeSceneFocusManager) {
    val event = service.preedit ?: return
    val anchor = service.preeditAnchor ?: return
    val representation = focusManager.focusedValueOf(LocalImePreeditRepresentation)
        ?: LocalImePreeditRepresentation.current
    val gap = with(LocalDensity.current) { 3.dp.roundToPx() }
    Popup(
        popupPositionProvider = remember(anchor, gap) { PreeditPosition(anchor, gap) },
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(Modifier.onGloballyPositioned { service.preeditBounds = it.boundsInWindow() }) {
            representation.Representation(event.fullText(), event.caretPosition())
        }
    }
}

private class PreeditPosition(private val caret: Rect, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val below = caret.bottom.roundToInt() + gap
        val above = caret.top.roundToInt() - gap - popupContentSize.height
        val y = if (below + popupContentSize.height <= windowSize.height) below else above
        // Popup 的 clippingEnabled 会把超出窗口的部分向内平移。
        return IntOffset(caret.left.roundToInt(), y)
    }
}
