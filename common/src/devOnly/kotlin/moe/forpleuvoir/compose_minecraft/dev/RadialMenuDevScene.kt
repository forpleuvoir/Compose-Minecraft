package moe.forpleuvoir.compose_minecraft.dev

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.forpleuvoir.compose_minecraft.dev.radialmenu.MouseButton
import moe.forpleuvoir.compose_minecraft.dev.radialmenu.RadialMenu
import moe.forpleuvoir.compose_minecraft.dev.radialmenu.RadialMenuAnimation
import moe.forpleuvoir.compose_minecraft.dev.radialmenu.RadialMenuDefaults
import moe.forpleuvoir.compose_minecraft.dev.radialmenu.rememberRadialMenuState
import moe.forpleuvoir.compose_minecraft.platform.screen.ComposeScreen
import moe.forpleuvoir.compose_minecraft.platform.ui.text.toTextStyle
import moe.forpleuvoir.compose_minecraft.platform.ui.text.withColor
import net.minecraft.network.chat.Style
import kotlin.math.roundToInt

/**
 * 轮盘菜单测试屏幕:左侧参数面板实时调整 HS RadialMenu 的几何、分页、颜色、倾斜与选中动画参数,
 * 右侧(面板收起时为全屏)渲染轮盘本体。
 */
@Composable
fun RadialMenuDevScene() {
    var panelVisible by remember { mutableStateOf(true) }

    // 几何
    var innerRadius by remember { mutableStateOf(RadialMenuDefaults.InnerRadius.value) }
    var outerRadius by remember { mutableStateOf(RadialMenuDefaults.OuterRadius.value) }
    var optionRadius by remember { mutableStateOf(RadialMenuDefaults.OptionRadius.value) }
    var startAngle by remember { mutableStateOf(RadialMenuDefaults.START_ANGLE_DEGREE) }
    var gap by remember { mutableStateOf(RadialMenuDefaults.GAP) }
    var cornerRadius by remember { mutableStateOf(RadialMenuDefaults.CornerRadius.value) }
    var borderWidth by remember { mutableStateOf(RadialMenuDefaults.BorderWidth.value) }
    var optionContentSize by remember { mutableStateOf(RadialMenuDefaults.OptionContentSize.value) }

    // 内容与分页
    var optionCount by remember { mutableStateOf(8) }
    var optionsPerPage by remember { mutableStateOf(RadialMenuDefaults.OPTIONS_PRE_PAGE) }
    var activeIndex by remember { mutableStateOf(-1) }

    // 倾斜
    var tiltDegree by remember { mutableStateOf(RadialMenuDefaults.TILT_DEGREE) }

    // 选中动画
    var sectorScale by remember { mutableStateOf(RadialMenuDefaults.Animation.sectorScale) }
    var sectorRadialOffset by remember { mutableStateOf(RadialMenuDefaults.Animation.sectorRadialOffset.value) }
    var contentScale by remember { mutableStateOf(RadialMenuDefaults.Animation.contentScale) }
    var contentRadialOffset by remember { mutableStateOf(RadialMenuDefaults.Animation.contentRadialOffset.value) }
    var animationDuration by remember { mutableStateOf(150) }

    // 颜色(ARGB 十六进制文本)
    var idleOuterHex by remember { mutableStateOf("7F000000") }
    var idleInnerHex by remember { mutableStateOf("33000000") }
    var idleBorderHex by remember { mutableStateOf("33FFFFFF") }
    var selectedOuterHex by remember { mutableStateOf("FFFF8899") }
    var selectedInnerHex by remember { mutableStateOf("33FF8899") }
    var selectedBorderHex by remember { mutableStateOf("FFFF8899") }

    var lastEvent by remember { mutableStateOf("(无)") }
    val menuState = rememberRadialMenuState()

    val idleOuterColor = parseHexColor(idleOuterHex, RadialMenuDefaults.IdleOuterColor)
    val idleInnerColor = parseHexColor(idleInnerHex, RadialMenuDefaults.IdleInnerColor)
    val idleBorderColor = parseHexColor(idleBorderHex, RadialMenuDefaults.IdleBorderColor)
    val selectedOuterColor = parseHexColor(selectedOuterHex, RadialMenuDefaults.SelectedOuterColor)
    val selectedInnerColor = parseHexColor(selectedInnerHex, RadialMenuDefaults.SelectedInnerColor)
    val selectedBorderColor = parseHexColor(selectedBorderHex, RadialMenuDefaults.SelectedBorderColor)

    val options = remember(optionCount) { List(optionCount) { it } }
    val pageCount = maxOf(1, (optionCount + optionsPerPage - 1) / optionsPerPage)
    val animation = remember(sectorScale, sectorRadialOffset, contentScale, contentRadialOffset, animationDuration) {
        RadialMenuAnimation(
            sectorScale = sectorScale,
            sectorRadialOffset = sectorRadialOffset.dp,
            contentScale = contentScale,
            contentRadialOffset = contentRadialOffset.dp,
            spec = tween(durationMillis = animationDuration, easing = FastOutSlowInEasing),
        )
    }

    val resetAll: () -> Unit = {
        innerRadius = RadialMenuDefaults.InnerRadius.value
        outerRadius = RadialMenuDefaults.OuterRadius.value
        optionRadius = RadialMenuDefaults.OptionRadius.value
        startAngle = RadialMenuDefaults.START_ANGLE_DEGREE
        gap = RadialMenuDefaults.GAP
        cornerRadius = RadialMenuDefaults.CornerRadius.value
        borderWidth = RadialMenuDefaults.BorderWidth.value
        optionContentSize = RadialMenuDefaults.OptionContentSize.value
        optionCount = 8
        optionsPerPage = RadialMenuDefaults.OPTIONS_PRE_PAGE
        activeIndex = -1
        tiltDegree = RadialMenuDefaults.TILT_DEGREE
        sectorScale = RadialMenuDefaults.Animation.sectorScale
        sectorRadialOffset = RadialMenuDefaults.Animation.sectorRadialOffset.value
        contentScale = RadialMenuDefaults.Animation.contentScale
        contentRadialOffset = RadialMenuDefaults.Animation.contentRadialOffset.value
        animationDuration = 150
        idleOuterHex = "7F000000"
        idleInnerHex = "33000000"
        idleBorderHex = "33FFFFFF"
        selectedOuterHex = "FFFF8899"
        selectedInnerHex = "33FF8899"
        selectedBorderHex = "FFFF8899"
        lastEvent = "(无)"
    }

    Row(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF101418))
    ) {
        if (panelVisible) {
            Column(
                Modifier
                    .width(380.dp)
                    .fillMaxHeight()
                    .background(Color(0xFF181D22))
                    .padding(8.dp)
            ) {
                DevMenuButton(
                    title = "← 返回主菜单",
                    subtitle = "Back to menu",
                    onClick = { if (!ComposeScreen.closeCurrent()) ComposeScreen.open { MinecraftDevSceneContent() } },
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        "轮盘菜单测试 (HS RadialMenu)",
                        style = Style.EMPTY.withColor(Color.White).withBold(true).toTextStyle(),
                        modifier = Modifier.weight(1f),
                    )
                    SmallButton("收起") { panelVisible = false }
                }
                BasicText(
                    "当前页: ${menuState.currentPageIndex + 1}/$pageCount   最近事件: $lastEvent",
                    style = Style.EMPTY.withColor(Color(0xFF80CBC4)).toTextStyle(),
                    modifier = Modifier.padding(top = 2.dp),
                )
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    SectionLabel("几何")
                    ParamSlider("innerRadius (dp)", innerRadius, 0f, 400f, 1f) { v ->
                        innerRadius = v.coerceAtMost(outerRadius - 1f)
                    }
                    ParamSlider("outerRadius (dp)", outerRadius, 50f, 600f, 1f) { v ->
                        outerRadius = v.coerceAtLeast(innerRadius + 1f)
                    }
                    ParamSlider("optionRadius (dp)", optionRadius, 0f, 600f, 1f) { optionRadius = it }
                    ParamSlider("startAngleDegree (°)", startAngle, -180f, 180f, 1f) { startAngle = it }
                    ParamSlider("gap (px)", gap, 0f, 48f, 0.5f) { gap = it }
                    ParamSlider("cornerRadius (dp)", cornerRadius, 0f, 40f, 0.5f) { cornerRadius = it }
                    ParamSlider("borderWidth (dp)", borderWidth, 0f, 12f, 0.5f) { borderWidth = it }
                    ParamSlider("optionContentSize (dp)", optionContentSize, 24f, 160f, 1f) { optionContentSize = it }

                    SectionLabel("内容与分页")
                    BasicText(
                        "optionsPerPage 快捷值",
                        style = Style.EMPTY.withColor(Color(0xFFCFD8DC)).toTextStyle(),
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (n in intArrayOf(3, 4, 5, 6, 8, 12)) {
                            SmallButton(n.toString()) { optionsPerPage = n }
                        }
                    }
                    StepperRow("optionsPerPage", optionsPerPage, 1, 16) { optionsPerPage = it }
                    StepperRow("optionCount", optionCount, 0, 64) { count ->
                        optionCount = count
                        if (activeIndex > count - 1) activeIndex = count - 1
                    }
                    StepperRow("activeIndex (-1=无)", activeIndex, -1, (optionCount - 1).coerceAtLeast(-1)) { activeIndex = it }

                    SectionLabel("倾斜")
                    ParamSlider("tiltDegree (°)", tiltDegree, 0f, 20f, 0.5f) { tiltDegree = it }

                    SectionLabel("选中动画")
                    ParamSlider("sectorScale", sectorScale, 0.5f, 1.5f, 0.01f) { sectorScale = it }
                    ParamSlider("sectorRadialOffset (dp)", sectorRadialOffset, -20f, 20f, 0.5f) { sectorRadialOffset = it }
                    ParamSlider("contentScale", contentScale, 0.5f, 1.6f, 0.01f) { contentScale = it }
                    ParamSlider("contentRadialOffset (dp)", contentRadialOffset, -20f, 20f, 0.5f) { contentRadialOffset = it }
                    StepperRow("动画时长 (ms)", animationDuration, 0, 600, step = 25) { animationDuration = it }
                    ActionButton("关闭选中动画 (Disabled)") {
                        sectorScale = 1f
                        sectorRadialOffset = 0f
                        contentScale = 1f
                        contentRadialOffset = 0f
                        animationDuration = 0
                    }

                    SectionLabel("颜色 (ARGB 十六进制)")
                    ColorRow("idleOuterColor", idleOuterHex, idleOuterColor) { idleOuterHex = it }
                    ColorRow("idleInnerColor", idleInnerHex, idleInnerColor) { idleInnerHex = it }
                    ColorRow("idleBorderColor", idleBorderHex, idleBorderColor) { idleBorderHex = it }
                    ColorRow("selectedOuterColor", selectedOuterHex, selectedOuterColor) { selectedOuterHex = it }
                    ColorRow("selectedInnerColor", selectedInnerHex, selectedInnerColor) { selectedInnerHex = it }
                    ColorRow("selectedBorderColor", selectedBorderHex, selectedBorderColor) { selectedBorderHex = it }

                    SectionLabel("操作")
                    ActionButton("重置全部参数为默认值") { resetAll() }
                }
            }
        }

        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            RadialMenu(
                options = options,
                state = menuState,
                innerRadius = innerRadius.dp,
                outerRadius = outerRadius.dp,
                optionRadius = optionRadius.dp,
                startAngleDegree = startAngle,
                gap = gap,
                cornerRadius = cornerRadius.dp,
                optionsPerPage = optionsPerPage,
                optionActive = { option -> option == activeIndex },
                optionContentSize = optionContentSize.dp,
                idleOuterColor = idleOuterColor,
                idleInnerColor = idleInnerColor,
                idleBorderColor = idleBorderColor,
                selectedOuterColor = selectedOuterColor,
                selectedInnerColor = selectedInnerColor,
                selectedBorderColor = selectedBorderColor,
                borderWidth = borderWidth.dp,
                tiltDegree = tiltDegree,
                animation = animation,
                onOptionClick = { option, button ->
                    lastEvent = "选项点击 ${option?.let { "#${it + 1}" } ?: "(无选项)"} / ${buttonName(button)}"
                },
                onEmptyClick = { button ->
                    lastEvent = "空白点击 / ${buttonName(button)}"
                },
                optionContent = { option, selected ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(if (selected) Color(0x55FFFFFF) else Color(0x22FFFFFF)),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            "#${option + 1}",
                            style = Style.EMPTY.withColor(Color.White).withBold(true).toTextStyle(),
                        )
                    }
                },
                centerContent = { selected ->
                    BasicText(
                        if (selected != null) "选中 #${selected + 1}" else "未选中",
                        style = Style.EMPTY.withColor(Color.White).toTextStyle(),
                    )
                },
            )
            if (!panelVisible) {
                Box(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    SmallButton("参数面板") { panelVisible = true }
                }
            }
        }
    }
}

private fun buttonName(button: MouseButton): String = when (button) {
    MouseButton.LEFT -> "LEFT"
    MouseButton.RIGHT -> "RIGHT"
    MouseButton.MIDDLE -> "MIDDLE"
    MouseButton.BUTTON_4 -> "BUTTON_4"
    MouseButton.BUTTON_5 -> "BUTTON_5"
}

/** 解析 6 位 RGB 或 8 位 ARGB 十六进制文本;格式不合法时返回 [fallback]。 */
private fun parseHexColor(hex: String, fallback: Color): Color {
    val cleaned = hex.trim().removePrefix("#")
    val value = cleaned.toLongOrNull(16) ?: return fallback
    return when (cleaned.length) {
        6 -> Color(0xFF000000L or value)
        8 -> Color(value)
        else -> fallback
    }
}

private fun formatParam(value: Float): String = ((value * 100f).roundToInt() / 100f).toString()

@Composable
private fun SectionLabel(text: String) {
    BasicText(
        text,
        style = Style.EMPTY.withColor(Color(0xFF80CBC4)).withBold(true).toTextStyle(),
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun SmallButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .background(Color(0xFF37474F))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = Style.EMPTY.withColor(Color.White).toTextStyle())
    }
}

@Composable
private fun ActionButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .background(Color(0xFF37474F))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = Style.EMPTY.withColor(Color.White).toTextStyle())
    }
}

@Composable
private fun StepperRow(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    step: Int = 1,
    onChange: (Int) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            label,
            style = Style.EMPTY.withColor(Color(0xFFCFD8DC)).toTextStyle(),
            modifier = Modifier.weight(1f),
        )
        SmallButton("-") { if (value > min) onChange((value - step).coerceAtLeast(min)) }
        BasicText(
            value.toString(),
            style = Style.EMPTY.withColor(Color(0xFFFFD54F)).toTextStyle(),
            modifier = Modifier.width(48.dp).padding(horizontal = 4.dp),
        )
        SmallButton("+") { if (value < max) onChange((value + step).coerceAtMost(max)) }
    }
}

@Composable
private fun ParamSlider(
    label: String,
    value: Float,
    min: Float,
    max: Float,
    step: Float,
    onChange: (Float) -> Unit,
) {
    var trackWidth by remember { mutableStateOf(1f) }
    val currentOnChange by rememberUpdatedState(onChange)
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth()) {
            BasicText(
                label,
                style = Style.EMPTY.withColor(Color(0xFFCFD8DC)).toTextStyle(),
                modifier = Modifier.weight(1f),
            )
            BasicText(formatParam(value), style = Style.EMPTY.withColor(Color(0xFFFFD54F)).toTextStyle())
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(22.dp)
                .onSizeChanged { trackWidth = it.width.toFloat().coerceAtLeast(1f) }
                .drawBehind {
                    val y = size.height / 2f
                    drawLine(
                        color = Color(0xFF455A64),
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 4f,
                    )
                    val fraction = if (max > min) ((value - min) / (max - min)).coerceIn(0f, 1f) else 0f
                    val x = fraction * size.width
                    drawLine(
                        color = Color(0xFF4DB6AC),
                        start = Offset(0f, y),
                        end = Offset(x, y),
                        strokeWidth = 4f,
                    )
                    drawCircle(color = Color(0xFFFFD54F), radius = 6f, center = Offset(x, y))
                }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val isPress = event.type == PointerEventType.Press
                            val isDrag = event.type == PointerEventType.Move && event.buttons.isPrimaryPressed
                            if (!isPress && !isDrag) continue
                            if (!event.buttons.isPrimaryPressed) continue
                            val change = event.changes.firstOrNull() ?: continue
                            val fraction = (change.position.x / trackWidth).coerceIn(0f, 1f)
                            val raw = min + fraction * (max - min)
                            val stepped = if (step > 0f) min + ((raw - min) / step).roundToInt() * step else raw
                            currentOnChange(stepped.coerceIn(min, max))
                            change.consume()
                        }
                    }
                }
        )
    }
}

@Composable
private fun ColorRow(
    label: String,
    hex: String,
    parsed: Color,
    onHexChange: (String) -> Unit,
) {
    val fieldState = rememberTextFieldState(hex)
    val currentOnHexChange by rememberUpdatedState(onHexChange)
    LaunchedEffect(hex) {
        if (fieldState.text.toString() != hex) {
            fieldState.setTextAndPlaceCursorAtEnd(hex)
        }
    }
    val text = fieldState.text.toString()
    LaunchedEffect(text) {
        if (text != hex) currentOnHexChange(text)
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            label,
            style = Style.EMPTY.withColor(Color(0xFFCFD8DC)).toTextStyle(),
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.size(18.dp).background(parsed))
        BasicTextField(
            state = fieldState,
            modifier = Modifier
                .width(100.dp)
                .padding(start = 4.dp)
                .background(Color(0xFF263238))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            textStyle = Style.EMPTY.withColor(Color.White),
            cursorBrush = SolidColor(Color.White),
            lineLimits = TextFieldLineLimits.SingleLine,
            fontSize = 12.sp,
        )
    }
}
