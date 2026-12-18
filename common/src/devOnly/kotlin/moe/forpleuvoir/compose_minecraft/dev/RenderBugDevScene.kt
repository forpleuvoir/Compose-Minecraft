package moe.forpleuvoir.compose_minecraft.dev

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val panel = Color(0xFF1C2633)
private val surface = Color(0xFF0D141E)
private val cyan = Color(0xFF54DCD3)
private val amber = Color(0xFFFFB85C)

@Composable
fun RenderBugDevScene() {
    BoxWithConstraints(
        Modifier.fillMaxSize().background(surface),
        contentAlignment = Alignment.TopCenter,
    ) {
        val compact = maxWidth < 680.dp
        val columns = if (maxWidth >= 1560.dp) 2 else 1
        Column(
            Modifier.widthIn(max = 920.dp * columns).fillMaxSize()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Label("渲染 Bug 复现", Color.White, 24)
            Label("左图为参考，右图调用待测 API。滚轮浏览，Esc 返回。")
            for (row in samples.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (sample in row) {
                        SamplePanel(sample, compact, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun SamplePanel(sample: Sample, compact: Boolean, modifier: Modifier) {
    val panelModifier = modifier.background(panel).padding(12.dp)
    if (compact) {
        Column(panelModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Description(sample)
            Comparison(sample)
        }
    } else {
        Row(
            panelModifier,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Description(sample, Modifier.weight(1f))
            Comparison(sample)
        }
    }
}

@Composable
private fun Label(text: String, color: Color = Color(0xFFBDCDDE), size: Int = 18) {
    BasicText(text, style = TextStyle(color = color, fontSize = size.sp))
}

@Composable
private fun Description(sample: Sample, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(sample.title, Color.White, 24)
        Label(sample.trigger)
        Label(sample.check, cyan)
    }
}

@Composable
private fun Comparison(sample: Sample) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Preview("预期", cyan, sample.reference)
        Preview("实际", amber, sample.actual)
    }
}

@Composable
private fun Preview(title: String, color: Color, draw: DrawScope.() -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Label(title, color)
        Canvas(Modifier.size(128.dp, 96.dp).background(surface).graphicsLayer {}, onDraw = draw)
    }
}

private class Sample(
    val title: String,
    val trigger: String,
    val check: String,
    val reference: DrawScope.() -> Unit,
    val actual: DrawScope.() -> Unit,
)

private fun DrawScope.frame() {
    drawRect(cyan, Offset(24f, 8f), Size(80f, 80f))
    drawRect(surface, Offset(44f, 28f), Size(40f, 40f))
}

private fun DrawScope.contours(rule: PathFillType, inner: Path.Direction) {
    drawPath(Path().apply {
        fillType = rule
        addRect(Rect(24f, 8f, 104f, 88f), Path.Direction.Clockwise)
        addRect(Rect(44f, 28f, 84f, 68f), inner)
    }, cyan)
}

private val samples = listOf(
    Sample(
        "01  嵌套裁剪",
        "依次退出两层 clipRect，再在右侧画橙块。",
        "橙块应完整显示。若消失，外层裁剪仍在生效。",
        reference = {
            drawRect(cyan, Offset(12f, 28f), Size(40f, 40f))
            drawRect(amber, Offset(76f, 28f), Size(40f, 40f))
        },
        actual = {
            clipRect(0f, 0f, 64f, 96f) {
                clipRect(12f, 28f, 52f, 68f) { drawRect(cyan) }
            }
            drawRect(amber, Offset(76f, 28f), Size(40f, 40f))
        },
    ),
    Sample(
        "02  图层回放虚线",
        "在 graphicsLayer 内画 100 px 长的线，实段和间隔各 10 px。",
        "应有五段青线。若连成实线，回放时丢失了虚线效果。",
        reference = {
            repeat(5) { drawRect(cyan, Offset(14f + it * 20f, 43f), Size(10f, 10f)) }
        },
        actual = {
            drawLine(cyan, Offset(14f, 48f), Offset(114f, 48f), strokeWidth = 10f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
        },
    ),
    Sample(
        "03  渐变后的纯色透明度",
        "先画透明度 25% 的渐变，再画不透明橙条。",
        "下方橙条应保持明亮。若变暗，上一笔的透明度影响了下一笔。",
        reference = { alphaBars(reference = true) },
        actual = { alphaBars(reference = false) },
    ),
    Sample(
        "04  扇形描边",
        "drawArc 使用 Stroke 和 useCenter = true，圆心在左下。",
        "应有水平和竖直两条半径。若只剩弧线，扇形未闭合。",
        reference = {
            drawPath(Path().apply {
                moveTo(28f, 82f)
                arcTo(Rect(-44f, 10f, 100f, 154f), -90f, 90f, false)
                close()
            }, cyan, style = Stroke(6f))
        },
        actual = {
            drawArc(cyan, -90f, 90f, true, Offset(-44f, 10f), Size(144f, 144f), style = Stroke(6f))
        },
    ),
    Sample(
        "05  奇偶填充",
        "同一个 Path 放入两个同向矩形，设置 EvenOdd。",
        "中心应留空。若整块填满，内轮廓没有挖孔。",
        reference = { frame() },
        actual = { contours(PathFillType.EvenOdd, Path.Direction.Clockwise) },
    ),
    Sample(
        "06  非零环绕填充",
        "同一个 Path 放入外顺时针、内逆时针的矩形，设置 NonZero。",
        "两个方向的绕数应抵消。中心若是青色，反向轮廓未生效。",
        reference = { frame() },
        actual = { contours(PathFillType.NonZero, Path.Direction.CounterClockwise) },
    ),
    Sample(
        "07  长距离线性渐变",
        "在 100 px 宽的矩形上显示 500 px 黑白渐变的前 20%。",
        "右端应为深灰色。若变成白色，渐变被压缩到了矩形宽度。",
        reference = { ramp(100f, Color(0xFF333333)) },
        actual = { ramp(500f, Color.White) },
    ),
    Sample(
        "08  单角圆角矩形",
        "Path.addRoundRect 只设置左上角半径 40 px。",
        "只有左上角应变圆。若四角全直，左上角半径未生效。",
        reference = {
            drawCircle(cyan, 40f, Offset(54f, 48f))
            drawRect(cyan, Offset(54f, 8f), Size(60f, 80f))
            drawRect(cyan, Offset(14f, 48f), Size(40f, 40f))
        },
        actual = {
            drawPath(Path().apply {
                addRoundRect(RoundRect(Rect(14f, 8f, 114f, 88f), topLeft = CornerRadius(40f)))
            }, cyan)
        },
    ),
    Sample(
        "09  平移后续画路径",
        "先画水平线，Path.translate 向右下平移，再相对向右延长 40 px。",
        "应是一条水平线。若向上折，续画仍从平移前的点计算。",
        reference = { drawLine(cyan, Offset(48f, 68f), Offset(118f, 68f), 6f) },
        actual = {
            drawPath(Path().apply {
                moveTo(8f, 12f)
                lineTo(38f, 12f)
                translate(Offset(40f, 56f))
                relativeLineTo(40f, 0f)
            }, cyan, style = Stroke(6f))
        },
    ),
    Sample(
        "10  点列表复用",
        "drawPoints 提交青色点后，复用同一个列表画下排橙色点。",
        "上青下橙各四点。若只剩橙点，第一次绘制跟随列表一起移动了。",
        reference = { pointRows(copyFirst = true) },
        actual = { pointRows(copyFirst = false) },
    ),
)

private fun DrawScope.alphaBars(reference: Boolean) {
    val bar = Size(104f, 26f)
    drawRect(Brush.horizontalGradient(listOf(cyan, amber)), Offset(12f, 14f), bar, alpha = 0.25f)
    if (reference) drawRect(SolidColor(amber), Offset(12f, 56f), bar)
    else drawRect(amber, Offset(12f, 56f), bar)
    // 将共享填充画笔的透明度复位，避免影响后续样例。
    drawRect(SolidColor(surface), Offset.Zero, Size(1f, 1f))
}

private fun DrawScope.ramp(width: Float, end: Color) {
    drawRect(
        Brush.horizontalGradient(listOf(Color.Black, end), startX = 14f, endX = 14f + width),
        Offset(14f, 18f), Size(100f, 60f),
    )
}

private fun DrawScope.pointRows(copyFirst: Boolean) {
    val points = MutableList(4) { Offset(22f + it * 28f, 28f) }
    drawPoints(if (copyFirst) points.toList() else points, PointMode.Points, cyan, strokeWidth = 14f)
    for (i in points.indices) points[i] = points[i].copy(y = 68f)
    drawPoints(points, PointMode.Points, amber, strokeWidth = 14f)
}
