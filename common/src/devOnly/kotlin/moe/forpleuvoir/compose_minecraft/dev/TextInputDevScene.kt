package moe.forpleuvoir.compose_minecraft.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import moe.forpleuvoir.compose_minecraft.platform.screen.ComposeScreen
import moe.forpleuvoir.compose_minecraft.platform.ui.text.LocalCharFilter
import moe.forpleuvoir.compose_minecraft.platform.ui.text.MinecraftFonts
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import moe.forpleuvoir.compose_minecraft.platform.ui.text.toTextStyle
import moe.forpleuvoir.compose_minecraft.platform.ui.text.withColor
import net.minecraft.network.chat.Style

private val RICH_KEYWORD_STYLE = SpanStyle(color = Color(0xFFC792EA), fontWeight = FontWeight.Bold)
private val RICH_NUMBER_STYLE = SpanStyle(color = Color(0xFFF78C6C))
private val RICH_ERROR_STYLE = SpanStyle(color = Color(0xFFFF5370), textDecoration = TextDecoration.Underline)
private val RICH_KEYWORD_REGEX = Regex("\\bval\\b")
private val RICH_NUMBER_REGEX = Regex("\\d+")

/** 对当前文本应用 token 样式:关键字 `val` 紫色加粗、数字橙色、`bad` 与 U+2423 红色下划线。 */
private fun TextFieldBuffer.applyRichTokenStyles() {
    val text = this.toString()
    RICH_KEYWORD_REGEX.findAll(text).forEach {
        addStyle(RICH_KEYWORD_STYLE, it.range.first, it.range.last + 1)
    }
    RICH_NUMBER_REGEX.findAll(text).forEach {
        addStyle(RICH_NUMBER_STYLE, it.range.first, it.range.last + 1)
    }
    val badStart = text.indexOf("bad")
    if (badStart >= 0) addStyle(RICH_ERROR_STYLE, badStart, badStart + 3)
    val markerStart = text.indexOf('\u2423')
    if (markerStart >= 0) addStyle(RICH_ERROR_STYLE, markerStart, markerStart + 1)
}

/**
 * 文本输入测试屏幕(独立 ComposeScreen,由总菜单按钮打开)。
 *
 * 验证项:
 * - 英文/数字/标点直接输入;
 * - 中文输入法上屏(Mc charTyped → typed KeyEvent(codePoint));
 * - 退格 / 方向键 / Home / End / Delete;
 * - Shift+方向键选区;鼠标点击定位光标;displayPos 水平滚动(输入超出视口);
 * - Ctrl+C / Ctrl+V / Ctrl+X 剪贴板(MC KeyboardHandler → 系统剪贴板);
 * - LocalCharFilter 字符过滤开关(第二个输入框屏蔽节号 §)。
 */
@Composable
fun TextInputDevScene() {
    val textFieldState = rememberTextFieldState("待到秋来九月八，我花开后百花杀。\n冲天香阵透长安，满城尽带黄金甲。")
    val filterFieldState = rememberTextFieldState()
    val focusRequester = remember { FocusRequester() }

    // 打开即聚焦主输入框
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xF0121212))
    ) {
        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
            DevMenuButton(
                title = "← 返回主菜单",
                subtitle = "Back to menu",
                onClick = { if (!ComposeScreen.closeCurrent()) ComposeScreen.open { MinecraftDevSceneContent() } },
            )

            DevMenuButton(
                title = "等宽测试界面",
                subtitle = "Back to menu",
                onClick = {
                    ComposeScreen.open {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            BasicTextField(
                                state = rememberTextFieldState(),
                                modifier =
                                    Modifier
                                        .padding(top = 4.dp)
                                        .size(360.dp, 640.dp)
                                        .background(Color(0xFF263238)),
                                textStyle = Style.EMPTY.withColor(Color.White).withFont(MinecraftFonts.FusionPixelMono),
                                cursorBrush = SolidColor(Color.White),
                            )
                        }
                    }
                },
            )
            BasicText(
                "文本输入测试",
                style = Style.EMPTY.withColor(Color.White).withBold(true).toTextStyle(),
            )
            BasicText(
                "直接键入(英文/中文输入法上屏);退格/方向键/Home/End/Delete;\n" +
                        "Shift+方向键选区;Ctrl+C/V/X 剪贴板;输入超出宽度时水平滚动",
                style = Style.EMPTY.withColor(Color(0xFFB0BEC5)).toTextStyle(),
            )
            // ── 换行诊断 A/B:同文案,纯文本 vs 多行输入框(连续串应字符硬切)──
            Column(Modifier.padding(top = 12.dp)) {
                BasicText("A 纯文本(对照):", color = { Color(0xFF80CBC4) })
                BasicText(
                    "System.out.println(\"helloworld\") System.out.println(\"hello world\") 0123456789ABCDEF",
                    color = { Color.White },
                    modifier = Modifier.width(220.dp),
                )
                BasicText("B 输入框(被测):", modifier = Modifier.padding(top = 6.dp))
                val wrapProbe = rememberTextFieldState("System.out.println(\"helloworld\") System.out.println(\"hello world\") 0123456789ABCDEF")
                BasicTextField(
                    state = wrapProbe,
                    textStyle = Style.EMPTY.withColor(Color.White),
                    modifier = Modifier.width(220.dp),
                )
            }

            Row {
                var editor by remember { mutableStateOf(true) }
                var show by remember { mutableStateOf(true) }

                Column {
                    Box(modifier = Modifier.clickable {
                        editor = !editor
                    }) {
                        BasicText("点我隐藏")
                    }
                    Box(modifier = Modifier.clickable {
                        show = !show
                    }) {
                        BasicText("点我隐藏")
                    }
                }
                if (editor)
                    BasicTextField(
                        state = textFieldState,
                        modifier =
                            Modifier
                                .width(360.dp)
                                .height(540.dp)
                                .focusRequester(focusRequester)
                                .background(Color(0xFF263238))
                                .padding(2.dp),
                        textStyle = Style.EMPTY.withColor(Color.White),
                        cursorBrush = SolidColor(Color.White),
                        lineLimits = TextFieldLineLimits.Default,
                    )

                val monoFieldState = rememberTextFieldState("x=128 y=64 z=-256 | if (a == b) { return 0 }")
                Spacer(modifier = Modifier.width(8.dp))
                BasicTextField(
                    state = monoFieldState,
                    modifier =
                        Modifier
                            .padding(top = 4.dp)
                            .size(360.dp, 640.dp)
                            .background(Color(0xFF263238)),
                    textStyle = Style.EMPTY.withColor(Color.White).withFont(MinecraftFonts.FusionPixelMono),
                    cursorBrush = SolidColor(Color.White),
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (show)
                    BasicText(
                        "text = ${textFieldState.text.toString().ifEmpty { "(empty)" }}",
                        style = Style.EMPTY.withColor(Color(0xFF80CBC4)).toTextStyle(),
                    )
            }

            BasicText(
                "LocalCharFilter 演示(此框屏蔽节号 §):",
                modifier = Modifier.padding(top = 8.dp),
                style = Style.EMPTY.withColor(Color(0xFFB0BEC5)).toTextStyle(),
            )
            val charFilter: (Int) -> Boolean = remember { { codepoint -> codepoint != 0x00A7 } }
            CompositionLocalProvider(LocalCharFilter provides charFilter) {
                BasicTextField(
                    state = filterFieldState,
                    modifier =
                        Modifier
                            .padding(top = 4.dp)
                            .width(220.dp)
                            .height(20.dp)
                            .background(Color(0xFF263238)),
                    textStyle = Style.EMPTY.withColor(Color.White),
                    cursorBrush = SolidColor(Color.White),
                )
            }
            BasicText(
                "text = ${filterFieldState.text.toString().ifEmpty { "(empty)" }}",
                style = Style.EMPTY.withColor(Color(0xFF80CBC4)).toTextStyle(),
            )

            // ── OutputTransformation 富文本样式(SpanStyle 颜色/加粗/下划线 + replace)──
            BasicText(
                "OutputTransformation 富文本样式:",
                modifier = Modifier.padding(top = 12.dp),
                style = Style.EMPTY.withColor(Color(0xFFB0BEC5)).toTextStyle(),
            )
            BasicText(
                "val 关键字紫色加粗、数字橙色、bad 与替换后的 ␣ 红色下划线;\n" +
                    "编辑文本后样式按新文本实时重算;单行框用于验证 IME 组合态下划线。",
                style = Style.EMPTY.withColor(Color(0xFF80CBC4)).toTextStyle(),
            )
            val richOutputTransformation = remember {
                OutputTransformation {
                    // 错误区间:"3  4" 的两个空格替换为一个 U+2423;后续样式坐标基于替换后的文本
                    val raw = this.toString()
                    val errorStart = raw.indexOf("3  4")
                    if (errorStart >= 0) {
                        replace(errorStart + 1, errorStart + 3, "\u2423")
                    }
                    applyRichTokenStyles()
                }
            }
            val richSingleOutputTransformation = remember {
                OutputTransformation { applyRichTokenStyles() }
            }
            val richMultiFieldState = rememberTextFieldState(
                "val answer = 42\nval bad = 3  4\nval ok = 7 + 8 + 100"
            )
            val richSingleFieldState = rememberTextFieldState(
                "val single = 1 + 2 + 3 + 4 + 5 + 6 + 7 + 8 + 9 + 10 + val bad = 3  4"
            )
            Column(Modifier.padding(top = 6.dp)) {
                BasicText("多行(addStyle + replace,可滚动):", style = Style.EMPTY.withColor(Color(0xFF78909C)).toTextStyle())
                BasicTextField(
                    state = richMultiFieldState,
                    modifier =
                        Modifier
                            .width(320.dp)
                            .height(112.dp)
                            .background(Color(0xFF263238))
                            .padding(4.dp),
                    textStyle = Style.EMPTY.withColor(Color(0xFFECEFF1)),
                    cursorBrush = SolidColor(Color.White),
                    lineLimits = TextFieldLineLimits.Default,
                    outputTransformation = richOutputTransformation,
                )
                BasicText(
                    "单行(addStyle,无 replace;IME 组合态下划线应与颜色共存,横向滚动):",
                    modifier = Modifier.padding(top = 6.dp),
                    style = Style.EMPTY.withColor(Color(0xFF78909C)).toTextStyle(),
                )
                BasicTextField(
                    state = richSingleFieldState,
                    modifier =
                        Modifier
                            .width(320.dp)
                            .height(28.dp)
                            .background(Color(0xFF263238))
                            .padding(4.dp),
                    textStyle = Style.EMPTY.withColor(Color(0xFFECEFF1)),
                    cursorBrush = SolidColor(Color.White),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    outputTransformation = richSingleOutputTransformation,
                )
            }
        }
    }
}
