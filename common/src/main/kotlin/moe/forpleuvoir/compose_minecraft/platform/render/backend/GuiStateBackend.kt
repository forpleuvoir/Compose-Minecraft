package moe.forpleuvoir.compose_minecraft.platform.render.backend

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.MinecraftCanvas.*
import moe.forpleuvoir.compose_minecraft.mc
import net.minecraft.client.gui.navigation.ScreenRectangle
import moe.forpleuvoir.compose_minecraft.platform.render.CustomDrawContext
import moe.forpleuvoir.compose_minecraft.platform.render.MinecraftRenderPlugins
import moe.forpleuvoir.compose_minecraft.platform.render.paint.ColorEvaluator
import moe.forpleuvoir.compose_minecraft.platform.render.paint.GradientField
import moe.forpleuvoir.compose_minecraft.platform.render.paint.toArgb
import moe.forpleuvoir.compose_minecraft.platform.render.pipeline.GuiCommandSink
import moe.forpleuvoir.compose_minecraft.platform.render.renderer.GeometryTessellator
import moe.forpleuvoir.compose_minecraft.platform.render.renderer.GuiTriangleRenderState
import moe.forpleuvoir.compose_minecraft.platform.render.renderer.MinecraftGuiTriangles
import moe.forpleuvoir.compose_minecraft.platform.render.renderer.MinecraftShadowRenderer
import moe.forpleuvoir.compose_minecraft.platform.render.text.*
import moe.forpleuvoir.compose_minecraft.platform.render.toMatrix3x2f
import moe.forpleuvoir.compose_minecraft.platform.render.toScreenRectangle
import moe.forpleuvoir.compose_minecraft.platform.render.util.BlendPipelines
import moe.forpleuvoir.compose_minecraft.platform.render.util.MinecraftImageTextureCache
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.state.gui.BlitRenderState
import net.minecraft.client.renderer.state.gui.ColoredRectangleRenderState
import net.minecraft.client.renderer.state.gui.GuiTextRenderState
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import androidx.compose.ui.graphics.MinecraftCanvas.DrawCommand
import moe.forpleuvoir.compose_minecraft.platform.render.pipeline.MinecraftRenderContext

/**
 * 2D GUI 回放后端(自 `MinecraftRenderContext.render` 2D 分支原样搬移)。
 *
 * 把 [DrawCommand] 提交为 MC 的 GuiElementRenderState(经 [GuiCommandSink]):
 * - 纯色矩形 → [BlitRenderState] 最快路径;其余几何 → [GeometryTessellator] CPU
 *   三角化 → [GuiTriangleRenderState](TRIANGLES pipeline);
 * - 文本 → [GuiTextRenderState];阴影 → [MinecraftShadowRenderer];图片 → blit 纹理;
 * - 三角形缓存([triangleCache],按几何指纹)与输出缓冲复用([triangleSink])
 *   保持原实现(行为零变更, 只搬移)。
 *
 * [sink] 为当前帧提交目标,由 [MinecraftRenderContext]
 * 每帧设置(收集器实例稳定)。
 */
internal class GuiStateBackend : GeometryBackend {

    /** 当前帧提交目标(由 MinecraftRenderContext.render 每帧设置) */
    internal var sink: GuiCommandSink? = null

    /** 三角化输出缓冲(每帧复用,避免分配) */
    private val triangleSink = GeometryTessellator.Sink()

    /**
     * 三角化结果缓存:按「命令几何内容 + aaScale + Paint 参数」指纹复用顶点数组。
     * 重复图形(相同内容与缩放)命中缓存直接复用,不再每帧重新三角化;
     * 内容变化(坐标/参数/缩放)指纹随之变化 → 自动失效重建。
     * 缓存数组被 [GuiTriangleRenderState] 只读共享;膨胀超限时整体清空。
     */
    private val triangleCache = HashMap<Long, FloatArray>()

    // ── GeometryBackend ─────────────────────────────────────────────────

    override fun drawRect(cmd: DrawRectCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        // 平台适配点(修复):矩形必须按 paint.style 分流 —— Fill 走 blit
        // 实心四边形(最快路径);Stroke 走三角化描边带(GeometryTessellator.
        // roundRect radius=0 退化为矩形描边)。原实现无条件 blit,导致
        // border(1.dp, color) 的描边矩形被画成整块实心色块,覆盖内部内容。
        if (cmd.paint.style == PaintingStyle.Fill && cmd.paint.shader == null) {
            sink.addElement(
                blit(
                    cmd.matrix, scissor,
                    cmd.left, cmd.top, cmd.right, cmd.bottom,
                    cmd.paint,
                )
            )
        } else {
            if (tryHairlineStrokeRect(sink, scissor, cmd.left, cmd.top, cmd.right, cmd.bottom, cmd.paint, cmd.matrix)) return
            addTriangles(sink, cmd, scissor) { sink ->
                val shader = cmd.paint.shader
                if (shader is LinearGradientShaderData && cmd.paint.style == PaintingStyle.Fill) {
                    val l = cmd.left
                    val t = cmd.top
                    val r = cmd.right
                    val b = cmd.bottom
                    val segs = (shader.colors.size - 1).coerceIn(1, 32)
                    val gradDx = shader.to.x - shader.from.x
                    val gradDy = shader.to.y - shader.from.y
                    // 沿梯度主方向细分
                    if (abs(gradDx) >= abs(gradDy)) {
                        for (i in 0 until segs) {
                            val x0 = l + (r - l) * i / segs
                            val x1 = l + (r - l) * (i + 1) / segs
                            sink.quad(x0, t, x1, t, x1, b, x0, b)
                        }
                    } else {
                        for (i in 0 until segs) {
                            val y0 = t + (b - t) * i / segs
                            val y1 = t + (b - t) * (i + 1) / segs
                            sink.quad(l, y0, r, y0, r, y1, l, y1)
                        }
                    }
                } else {
                    GeometryTessellator.roundRect(
                        cmd.left, cmd.top, cmd.right, cmd.bottom,
                        0f, 0f,
                        fill = cmd.paint.style == PaintingStyle.Fill,
                        strokeWidth = cmd.paint.strokeWidth,
                        sink = sink,
                        join = cmd.paint.strokeJoin,
                        miterLimit = cmd.paint.strokeMiterLimit,
                        pathEffect = cmd.paint.pathEffect,
                    )
                }
            }
        }
    }

    override fun drawRoundRect(cmd: DrawRoundRectCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        // 圆角为 0(或小于 1px)时退化为矩形;带圆角走三角化。
        // Stroke 样式一律走三角化(描边带),不能走实心 blit。
        // 渐变着色器存在时强制走三角化(顶点色插值),不能走实心 blit。
        if (cmd.radiusX <= 1f && cmd.radiusY <= 1f &&
            cmd.paint.style == PaintingStyle.Fill && cmd.paint.shader == null
        ) {
            sink.addElement(
                blit(
                    cmd.matrix, scissor,
                    cmd.left, cmd.top, cmd.right, cmd.bottom,
                    cmd.paint,
                )
            )
        } else {
            if (cmd.radiusX <= 1f && cmd.radiusY <= 1f &&
                tryHairlineStrokeRect(sink, scissor, cmd.left, cmd.top, cmd.right, cmd.bottom, cmd.paint, cmd.matrix)
            ) return
            addTriangles(sink, cmd, scissor) { sink ->
                GeometryTessellator.roundRect(
                    cmd.left, cmd.top, cmd.right, cmd.bottom,
                    cmd.radiusX, cmd.radiusY,
                    fill = cmd.paint.style == PaintingStyle.Fill,
                    strokeWidth = cmd.paint.strokeWidth,
                    sink = sink,
                    join = cmd.paint.strokeJoin,
                    miterLimit = cmd.paint.strokeMiterLimit,
                    pathEffect = cmd.paint.pathEffect,
                )
            }
        }
    }

    override fun drawOval(cmd: DrawOvalCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        addTriangles(sink, cmd, scissor) { sink ->
            GeometryTessellator.oval(
                cmd.left, cmd.top, cmd.right, cmd.bottom,
                fill = cmd.paint.style == PaintingStyle.Fill,
                strokeWidth = cmd.paint.strokeWidth,
                sink = sink,
                join = cmd.paint.strokeJoin,
                miterLimit = cmd.paint.strokeMiterLimit,
                pathEffect = cmd.paint.pathEffect,
            )
        }
    }

    override fun drawCircle(cmd: DrawCircleCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        addTriangles(sink, cmd, scissor) { sink ->
            GeometryTessellator.circle(
                cmd.centerX, cmd.centerY, cmd.radius,
                fill = cmd.paint.style == PaintingStyle.Fill,
                strokeWidth = cmd.paint.strokeWidth,
                sink = sink,
                join = cmd.paint.strokeJoin,
                miterLimit = cmd.paint.strokeMiterLimit,
                pathEffect = cmd.paint.pathEffect,
            )
        }
    }

    override fun drawArc(cmd: DrawArcCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        addTriangles(sink, cmd, scissor) { sink ->
            GeometryTessellator.arc(
                cmd.left, cmd.top, cmd.right, cmd.bottom,
                cmd.startAngle, cmd.sweepAngle, cmd.useCenter,
                cap = cmd.paint.strokeCap,
                fill = cmd.paint.style == PaintingStyle.Fill,
                strokeWidth = cmd.paint.strokeWidth,
                sink = sink,
                join = cmd.paint.strokeJoin,
                miterLimit = cmd.paint.strokeMiterLimit,
                pathEffect = cmd.paint.pathEffect,
            )
        }
    }

    override fun drawLine(cmd: DrawLineCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        if (tryHairlineStrokeLine(sink, scissor, cmd)) return
        addTriangles(sink, cmd, scissor) { sink ->
            GeometryTessellator.line(
                cmd.p1x, cmd.p1y, cmd.p2x, cmd.p2y,
                cmd.paint.strokeWidth,
                cmd.paint.strokeCap,
                sink = sink,
                join = cmd.paint.strokeJoin,
                miterLimit = cmd.paint.strokeMiterLimit,
                pathEffect = cmd.paint.pathEffect,
            )
        }
    }

    override fun drawPath(cmd: DrawPathCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        addTriangles(sink, cmd, scissor) { sink ->
            GeometryTessellator.path(
                cmd.segments,
                fillType = cmd.fillType,
                fill = cmd.paint.style == PaintingStyle.Fill,
                strokeWidth = cmd.paint.strokeWidth,
                cap = cmd.paint.strokeCap,
                sink = sink,
                join = cmd.paint.strokeJoin,
                miterLimit = cmd.paint.strokeMiterLimit,
                pathEffect = cmd.paint.pathEffect,
            )
        }
    }

    override fun drawPoints(cmd: DrawPointsCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        addTriangles(sink, cmd, scissor) { sink ->
            GeometryTessellator.points(
                cmd.pointMode, cmd.points,
                cmd.paint.strokeWidth,
                cmd.paint.strokeCap,
                sink = sink,
                join = cmd.paint.strokeJoin,
                miterLimit = cmd.paint.strokeMiterLimit,
                pathEffect = cmd.paint.pathEffect,
            )
        }
    }

    override fun drawText(cmd: DrawTextCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        // (A2/A3):通道由命令携带的字体绑定唯一决定 —— 无模式开关、
        // 无白名单特判。VANILLA 定向 = 全部位图通道渲染(归属 id 不变)。
        val font = cmd.font ?: FontResolver.resolveNative(cmd.style)
        when {
            cmd.backend == TextRenderBackend.VANILLA ->
                submitOwnedRun(cmd, font, scissor, sink, allowStb = false)
            font.font.channel == FontChannel.STB_VECTOR -> {
                val scr = scissor?.toScreenRectangle()
                if (!TrueTypeTextWriter.trySubmit(cmd, scr, sink, font)) {
                    // 写器拒绝(极端情形):整段落位图终端兜底(D4)
                    bitmapTerminalFallback(cmd, font, scr, sink)
                } else if (TextRenderConfig.debugTextBounds) {
                    drawDebugTextBounds(cmd, font, scissor, sink)
                }
            }
            else -> submitOwnedRun(cmd, font, scissor, sink, allowStb = true)
        }
    }

    /**
     * 按码点归属([ResolvedFont.ownerOf],I6 全覆盖回退)切段提交:
     * - STB_VECTOR 归属段 → 写器(携带归属绑定);
     * - MC_FREETYPE / MC_BITMAP 归属段 → 位图助手(锚点/pose 比单点);
     * - 推进一律用主绑定度量(与布局前缀和严格同源,I2)。
     */
    private fun submitOwnedRun(
        cmd: DrawTextCommand,
        primary: ResolvedFont,
        scissor: Rect?,
        sink: GuiCommandSink,
        allowStb: Boolean,
    ) {
        val scr = scissor?.toScreenRectangle()
        var i = 0
        val n = cmd.text.length
        var segStart = 0
        var segX = cmd.x
        var penX = 0f
        var prevCp = -1
        var cur: GlyphOwner? = null
        fun flush(endIdx: Int) {
            val owner = cur ?: return
            val text = cmd.text.substring(segStart, endIdx)
            val resolved = FontResolver
                .resolve(owner.font.id, primary.spec)
            val segCmd = DrawTextCommand(
                matrix = cmd.matrix, clip = cmd.clip, text = text,
                x = segX, y = cmd.y, style = cmd.style, alpha = cmd.alpha,
                shader = cmd.shader, backend = cmd.backend, font = resolved,
            )
            when {
                allowStb && owner.channel == FontChannel.STB_VECTOR ->
                    if (!TrueTypeTextWriter.trySubmit(segCmd, scr, sink, resolved)) {
                        bitmapTerminalFallback(segCmd, resolved, scr, sink)
                    }
                cmd.shader != null -> splitGradientBitmapChars(
                    segCmd, resolved, owner, scr, sink,
                    penStart = segX,
                    lineBaselineY = cmd.y + primary.baselineFromTopPx,
                )
                else -> VanillaBitmapSubmitter.submitFor(
                    cmd = segCmd, sink = sink, scissor = scr,
                    text = text, font = resolved, fontId = owner.font.id,
                    xBaseline = segX,
                    // 回退段锚点 = 行基线:submit 的 y 语义即最终基线
                    //(内部 −7 网格补偿唯一一份);与 TrueTypeTextWriter.flushVanilla
                    // 的  补偿同一规则 —— 回退字形必须压在 primary 行基线上,
                    // 否则非位图主字体下回退段整体上浮(视觉"顶部对齐")
                    yBaseline = cmd.y + primary.baselineFromTopPx,
                    colorArgb = solidArgb(cmd),
                )
            }
        }
        while (i < n) {
            val cp = cmd.text.codePointAt(i)
            val cc = Character.charCount(cp)
            val owner = primary.ownerForChannel(cp, allowStb)
            if (cur != null && owner != cur) {
                flush(i)
                segStart = i
                segX = cmd.x + penX
            }
            cur = owner
            penX += primary.metrics.advance(cp) + primary.metrics.kern(prevCp, cp)
            prevCp = cp
            i += cc
        }
        flush(n)
        if (TextRenderConfig.debugTextBounds) drawDebugTextBounds(cmd, primary, scissor, sink)
    }

    /** 渐变位图字符阶梯(原版 sink 一段一色限制;推进与布局同源) */
    private fun splitGradientBitmapChars(
        cmd: DrawTextCommand,
        resolved: ResolvedFont,
        owner: GlyphOwner,
        scr: ScreenRectangle?,
        sink: GuiCommandSink,
        penStart: Float,
        /** 行基线 y:回退段锚点唯一来源,语义同 flush 注释 */
        lineBaselineY: Float,
    ) {
        var penX = penStart
        var i = 0
        while (i < cmd.text.length) {
            val cp = cmd.text.codePointAt(i)
            val cc = Character.charCount(cp)
            val ch = cmd.text.substring(i, i + cc)
            val adv = resolved.metrics.advance(cp)
            val color = ColorEvaluator.sampleGradient(
                ColorEvaluator.gradientTAt(penX + adv / 2f, cmd.y + resolved.lineHeightPx / 2f, cmd.shader!!),
                cmd.shader,
                cmd.alpha,
            )
            VanillaBitmapSubmitter.submitFor(
                cmd = cmd, sink = sink, scissor = scr,
                text = ch, font = resolved, fontId = owner.font.id,
                xBaseline = penX, yBaseline = lineBaselineY,
                colorArgb = color,
            )
            penX += adv
            i += cc
        }
    }

    /** 写器拒绝时的位图终端整段兜底(D4) */
    private fun bitmapTerminalFallback(
        cmd: DrawTextCommand,
        primary: ResolvedFont,
        scr: ScreenRectangle?,
        sink: GuiCommandSink,
    ) {
        val terminal = FontResolver
            .resolve(
                BuiltinFonts.uniFontTerminal.id,
                primary.spec,
            )
        VanillaBitmapSubmitter.submitFor(
            cmd = cmd, sink = sink, scissor = scr,
            text = cmd.text, font = terminal,
            fontId = net.minecraft.network.chat.FontDescription.DEFAULT,
            xBaseline = cmd.x, yBaseline = cmd.y + primary.baselineFromTopPx,
            colorArgb = solidArgb(cmd),
        )
    }

    /** 样式色 × alpha → ARGB(与写器取色同一语义) */
    private fun solidArgb(cmd: DrawTextCommand): Int {
        val alphaByte = (cmd.alpha * 255f).roundToInt().coerceIn(0, 255)
        val baseColor = cmd.style.color?.value?.or(0xFF000000.toInt()) ?: 0xFFFFFFFF.toInt()
        return (baseColor and 0x00FFFFFF) or (alphaByte shl 24)
    }

    /**
     * 调试:绘制文本 run 的行盒轮廓 + 基线标记。坐标为命令局部空间,
     * 经命令矩阵变换后与字形同步缩放 —— 两种渲染器画的是同一逻辑盒。
     *
     * 实现:白像素 quad 走 gui_text 浮点管线(非 ColoredRectangleRenderState ——
     * 后者把局部坐标取整,1/scale 厚度的细线在大字号下会整条消失,实测反馈)。
     * 厚度 = 精确 1 屏幕像素。
     */
    private fun drawDebugTextBounds(
        cmd: DrawTextCommand,
        font: ResolvedFont,
        scissor: Rect?,
        sink: GuiCommandSink,
    ) {
        MinecraftGuiText.ensureCompiled()
        val ms = max(0.05f, matrixScale(cmd.matrix))
        val metrics = font.metrics
        var width = 0f
        var i = 0
        while (i < cmd.text.length) {
            val cp = cmd.text.codePointAt(i)
            i += Character.charCount(cp)
            width += metrics.advance(cp)
        }
        val height = metrics.lineHeight
        val baseline = cmd.y + metrics.baselineFromTop
        // 1 屏幕像素的局部厚度
        val t = 1f / ms
        val (page, wu, wv) = GlyphAtlas.whiteTexelUV()
        val scr = scissor?.toScreenRectangle()

        fun quad(l: Float, tp: Float, r: Float, b: Float, argb: Int) {
            sink.addElement(
                GuiGlyphRenderState(
                    pose = cmd.matrix.toMatrix3x2f(),
                    scissor = scr,
                    vertices = floatArrayOf(
                        l, tp, wu, wv,
                        r, tp, wu, wv,
                        l, b, wu, wv,
                        l, b, wu, wv,
                        r, tp, wu, wv,
                        r, b, wu, wv,
                    ),
                    colors = IntArray(6) { argb },
                    pageIndex = page,
                )
            )
        }

        // 行盒四边(绿)
        quad(cmd.x, cmd.y, cmd.x + width, cmd.y + t, DBG_BOUNDS_COLOR)
        quad(cmd.x, cmd.y + height - t, cmd.x + width, cmd.y + height, DBG_BOUNDS_COLOR)
        quad(cmd.x, cmd.y, cmd.x + t, cmd.y + height, DBG_BOUNDS_COLOR)
        quad(cmd.x + width - t, cmd.y, cmd.x + width, cmd.y + height, DBG_BOUNDS_COLOR)
        // 基线(红)
        quad(cmd.x, baseline - t, cmd.x + width, baseline, DBG_BASELINE_COLOR)
    }

    override fun drawGradientRect(cmd: DrawGradientRectCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        //  阴影(渐变保底):MC 原生双色垂直渐变矩形(GUI pipeline,与 blit 同排序组,
        // 阴影命令先记录先绘制,层级正确)
        sink.addElement(
            ColoredRectangleRenderState(
                RenderPipelines.GUI,
                TextureSetup.noTexture(),
                cmd.matrix.toMatrix3x2f(),
                cmd.left.roundToInt(),
                cmd.top.roundToInt(),
                cmd.right.roundToInt(),
                cmd.bottom.roundToInt(),
                cmd.topColorArgb,
                cmd.bottomColorArgb,
                scissor?.toScreenRectangle(),
            )
        )
    }

    override fun drawShadow(cmd: DrawShadowCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        //  阴影(GPU 距离场):CPU 三角化 + 每顶点距离场,
        // gui_shadow shader 高斯模糊解析解生成软阴影(参照 Skia SkShadowUtils)
        MinecraftShadowRenderer.renderShadow(
            sink = sink,
            matrix = cmd.matrix,
            left = cmd.left,
            top = cmd.top,
            right = cmd.right,
            bottom = cmd.bottom,
            elevation = cmd.elevation,
            offsetX = cmd.offsetX,
            offsetY = cmd.offsetY,
            cornerRadius = cmd.cornerRadius,
            pathSegments = cmd.pathSegments,
            ambientColorArgb = cmd.ambientColorArgb,
            spotColorArgb = cmd.spotColorArgb,
            scissor = scissor?.toScreenRectangle(),
        )
    }

    override fun drawImageRect(cmd: DrawImageRectCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        sink.addElement(blitImage(cmd, scissor))
    }

    override fun drawVertices(cmd: DrawVerticesCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return
        addVertices(sink, cmd, scissor)
    }

    override fun drawCustom(cmd: DrawCustomCommand) {
        val sink = sink ?: return
        val scissor = scissorFor(cmd)
        if (cmd.clip != null && scissor == null) return

        // 重建绘制参数快照为 MinecraftPaint(Paint 接口,插件可读全部公开字段)
        val paint = cmd.paint?.let { snap ->
            MinecraftPaint(
                color = snap.color,
                alpha = snap.alpha,
                style = snap.style,
                strokeWidth = snap.strokeWidth,
                strokeCap = snap.strokeCap,
                filterQuality = snap.filterQuality,
                blendMode = snap.blendMode,
                shader = snap.shader,
            ).apply {
                nativeColorFilter = snap.colorFilter
            }
        }

        // 委托给已注册的插件(包括默认注册的 mc_texture 等)
        val ctx = CustomDrawContext(
            sink = sink,
            matrix = cmd.matrix,
            clip = cmd.clip,
            scissor = scissor,
            layer3D = cmd.layer3D,
            paint = paint,
        )
        MinecraftRenderPlugins.dispatch(cmd.tag, cmd.data, ctx)
    }

    // ── hairline 特化(轴对齐 1px 描边 → 像素对齐填充条)────────────────────

    /**
     * 轴对齐 hairline 特化(T.3):物理线宽 ≤ 1px 且矩阵轴对齐(无旋转/剪切)时,
     * 描边转为像素对齐的 1px 填充矩形(blit 硬边)。
     *
     * 背景:距离场 AA 下 1px 描边的峰值 coverage 只有半宽 0.5px,
     * smoothstep(-1,1) 峰值 alpha 仅 ~84% 且边缘拖尾 ~2px;四条边的亚像素
     * 相位不同 → 矩形描边四边明暗/粗细不一致。填充条走 blit 实心路径,
     * 四边绝对一致,与原版 GUI 边框观感相同。
     */

    /** 矩阵是否轴对齐(仅平移 + 正缩放,无旋转/剪切) */
    private fun isAxisAligned(m: FloatArray): Boolean =
        m[1] == 0f && m[4] == 0f && m[0] > 0f && m[5] > 0f

    /** hairline 物理线宽(strokeWidth ≤ 0 → 1px 局部;Compose hairline 语义) */
    private fun hairlineWidthPx(strokeWidth: Float, aaScale: Float): Float =
        (if (strokeWidth <= 0f) 1f else strokeWidth) * aaScale

    /** 提交一条设备空间(场景 px)整数坐标填充矩形(单位矩阵,blit 硬边) */
    private fun blitAxisRect(
        sink: GuiCommandSink, scissor: Rect?,
        x0: Int, y0: Int, x1: Int, y1: Int,
        paint: PaintSnapshot,
    ) {
        if (x1 <= x0 || y1 <= y0) return
        sink.addElement(
            blit(IDENTITY_MATRIX, scissor, x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), paint)
        )
    }

    /**
     * 描边矩形 hairline 特化:返回 true 表示已提交(调用方直接 return)。
     * 每边描边带 [中心 ± w/2] 取整为 1px 填充条;左右通高、上下内缩,
     * 角部无重叠(半透明色也不会双混合变深);≤ 2px 的极小矩形整体填充。
     */
    private fun tryHairlineStrokeRect(
        sink: GuiCommandSink, scissor: Rect?,
        left: Float, top: Float, right: Float, bottom: Float,
        paint: PaintSnapshot, matrix: FloatArray,
    ): Boolean {
        if (paint.style != PaintingStyle.Stroke || paint.shader != null || paint.pathEffect != null) return false
        if (!isAxisAligned(matrix)) return false
        val sx = matrix[0]
        val sy = matrix[5]
        val w = hairlineWidthPx(paint.strokeWidth, max(sx, sy))
        if (w > 1.01f) return false
        val hw = w / 2f
        // 每边取覆盖最大的像素列/行;整数坐标并列(50/50)时统一打破向矩形内侧,
        // 四边都压在填充之上,半透明描边四边的底色才一致。GUI 坐标非负,截断即 floor。
        val x0 = (left * sx + matrix[12] - hw + 0.5f + 1e-3f).toInt()
        val y0 = (top * sy + matrix[13] - hw + 0.5f + 1e-3f).toInt()
        val x1 = (right * sx + matrix[12] - hw + 0.5f - 1e-3f).toInt() + 1
        val y1 = (bottom * sy + matrix[13] - hw + 0.5f - 1e-3f).toInt() + 1
        if (x1 - x0 <= 2 || y1 - y0 <= 2) {
            // 极小矩形:整个区域都是边框 → 整体填充
            blitAxisRect(sink, scissor, x0, y0, x1, y1, paint)
            return true
        }
        blitAxisRect(sink, scissor, x0, y0, x0 + 1, y1, paint)
        blitAxisRect(sink, scissor, x1 - 1, y0, x1, y1, paint)
        blitAxisRect(sink, scissor, x0 + 1, y0, x1 - 1, y0 + 1, paint)
        blitAxisRect(sink, scissor, x0 + 1, y1 - 1, x1 - 1, y1, paint)
        return true
    }

    /**
     * 线段 hairline 特化:仅轴对齐(水平/垂直)线段;Round cap 需要 AA 半圆,
     * 保持走三角化(返回 false)。
     */
    private fun tryHairlineStrokeLine(sink: GuiCommandSink, scissor: Rect?, cmd: DrawLineCommand): Boolean {
        val paint = cmd.paint
        if (paint.shader != null || paint.pathEffect != null) return false
        if (paint.strokeCap == StrokeCap.Round) return false
        val m = cmd.matrix
        if (!isAxisAligned(m)) return false
        val sx = m[0]
        val sy = m[5]
        val w = hairlineWidthPx(paint.strokeWidth, max(sx, sy))
        if (w > 1.01f) return false
        val hw = w / 2f
        val ext = if (paint.strokeCap == StrokeCap.Square) hw else 0f
        val x1 = cmd.p1x * sx + m[12]
        val y1 = cmd.p1y * sy + m[13]
        val x2 = cmd.p2x * sx + m[12]
        val y2 = cmd.p2y * sy + m[13]
        when {
            abs(x1 - x2) < 0.01f -> {
                val x0 = (x1 - hw).roundToInt()
                val y0 = (minOf(y1, y2) - ext).roundToInt()
                val yEnd = (maxOf(y1, y2) + ext).roundToInt()
                blitAxisRect(sink, scissor, x0, y0, x0 + 1, yEnd, paint)
            }

            abs(y1 - y2) < 0.01f -> {
                val y0 = (y1 - hw).roundToInt()
                val x0 = (minOf(x1, x2) - ext).roundToInt()
                val xEnd = (maxOf(x1, x2) + ext).roundToInt()
                blitAxisRect(sink, scissor, x0, y0, xEnd, y0 + 1, paint)
            }

            else                 -> return false
        }
        return true
    }

    // ── scissor(原 render 循环内联逻辑,提取为单方法)──────────────────

    /**
     * 平台适配点(兜底):MC 的 enableScissor 对 "宽高 <= 0" 直接抛
     * IllegalArgumentException("Scissor size must be >0")。两个来源:
     * 1. 退化裁剪(空、反转、NaN、亚像素高度)—— 用四舍五入后的整数尺寸判定;
     * 2. 裁剪矩形完全落在窗口外 —— MC 钳制后高/宽会变成 0 同样崩溃,
     *    因此先与窗口矩形相交,相交为空则整条命令跳过。
     */
    private fun scissorFor(command: DrawCommand): Rect? {
        val windowState = mc.gameRenderer.gameRenderState().windowRenderState
        // 场景尺寸 = 窗口像素(1:1),不再除 guiScale
        val windowWidth = windowState.width.toFloat()
        val windowHeight = windowState.height.toFloat()
        return command.clip?.let { raw ->
            val clamped = raw.intersect(Rect(0f, 0f, windowWidth, windowHeight))
            val l = clamped.left.roundToInt()
            val t = clamped.top.roundToInt()
            val r = clamped.right.roundToInt()
            val b = clamped.bottom.roundToInt()
            if (r > l && b > t) Rect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat()) else null
        }
    }

    // ── 提交辅助(自 MinecraftRenderContext 原样搬移)────────────────────────

    /**
     * 三角化一条几何命令并作为 [GuiTriangleRenderState] 提交。
     * 空几何(三角化结果无顶点)自动跳过;pipeline 首次使用时懒编译。
     * coverage 的屏幕像素距离按「矩阵最大轴缩放 × guiScale」换算。
     */
    private fun addTriangles(
        sink: GuiCommandSink,
        command: DrawCommand,
        scissor: Rect?,
        tessellate: (GeometryTessellator.Sink) -> Unit,
    ) {
        val paint = command.paint ?: return
        val aaScale = matrixScale(command.matrix)
        val key = geometryFingerprint(command, paint, aaScale)
        var vertices = triangleCache[key]
        if (vertices == null) {
            triangleSink.aaScale = aaScale
            // 渐变场:让三角化器感知着色器(径向/扫描需在填充网格内部补采样顶点)
            triangleSink.gradientField = GradientField.of(paint.shader)
            triangleSink.clear()
            tessellate(triangleSink)
            if (triangleSink.vertexCount < 3) return
            vertices = triangleSink.toArray()
            if (triangleCache.size > 1024) triangleCache.clear()
            triangleCache[key] = vertices
        }
        MinecraftGuiTriangles.ensureCompiled()
        BlendPipelines.ensureCompiled()
        val shader = paint.shader
        // alpha 作为透明度:按模式解算实际管线(替换/擦除族退化为 SrcOver)与提交颜色
        val blendMode = BlendPipelines.fadeBlendMode(paint.blendMode)
        val vertexColors: IntArray?
        if (shader != null) {
            val colors = ColorEvaluator.gradientVertexColors(shader, vertices, paint.alpha, paint.colorFilter)
            val faded = IntArray(colors.size)
            for (i in faded.indices) faded[i] = BlendPipelines.fadeColor(paint.blendMode, colors[i])
            vertexColors = faded
        } else {
            vertexColors = null
        }
        sink.addElement(
            GuiTriangleRenderState(
                pose = command.matrix.toMatrix3x2f(),
                colorArgb = BlendPipelines.fadeColor(paint.blendMode, paint.toArgb()),
                scissor = scissor?.toScreenRectangle(),
                vertices = vertices,
                stroke = paint.style == PaintingStyle.Stroke,
                blendMode = blendMode,
                vertexColors = vertexColors,
            )
        )
    }

    /**
     * 顶点网格命令回放:按 [DrawVerticesCommand.vertexMode] 与索引展开
     * 三角形,逐顶点色(源色 × Paint.alpha + colorFilter)提交
     * [GuiTriangleRenderState(vertexColors)] —— GPU 顶点色插值产生渐变。
     *
     * - 无 AA:内部实心 coverage = 大数(顶点网格无轮廓距离场);
     * - 纹理坐标忽略(平台 GUI shader 无纹理采样);
     * - 3D 图层下走 PerspectiveBackend 的 CPU 透视路径。
     */
    private fun addVertices(
        sink: GuiCommandSink,
        command: DrawVerticesCommand,
        scissor: Rect?,
    ) {
        val paint = command.paint
        val vc = command.positions.size / 2
        if (vc < 3) return
        val alphaMul = paint.alpha
        val srcColors = command.colors
        // 逐顶点:alpha 叠加 + colorFilter;再按模式把 alpha 解算为透明度(见 fadeColor)
        val vertColors = IntArray(vc) { i ->
            val c = ColorEvaluator.applyColorFilter(ColorEvaluator.scaleAlpha(srcColors[i], alphaMul), paint.colorFilter)
            BlendPipelines.fadeColor(paint.blendMode, c)
        }
        // 预估输出:indices 非空按索引数,否则按顶点数
        val maxTris = if (command.indices.isNotEmpty()) command.indices.size else vc
        var out = FloatArray(maxTris * 9)
        var outColors = IntArray(maxTris * 3)
        var count = 0
        fun emit(ai: Int, bi: Int, ci: Int) {
            if (count + 9 > out.size) {
                out = out.copyOf(out.size * 2)
                outColors = outColors.copyOf(outColors.size * 2)
            }
            out[count] = command.positions[ai * 2]
            out[count + 1] = command.positions[ai * 2 + 1]
            out[count + 2] = OPAQUE_COVERAGE
            outColors[count / 3] = vertColors[ai]
            out[count + 3] = command.positions[bi * 2]
            out[count + 4] = command.positions[bi * 2 + 1]
            out[count + 5] = OPAQUE_COVERAGE
            outColors[count / 3 + 1] = vertColors[bi]
            out[count + 6] = command.positions[ci * 2]
            out[count + 7] = command.positions[ci * 2 + 1]
            out[count + 8] = OPAQUE_COVERAGE
            outColors[count / 3 + 2] = vertColors[ci]
            count += 9
        }

        val idx = command.indices
        if (idx.isNotEmpty()) {
            when (command.vertexMode) {
                VertexMode.Triangles     -> {
                    var i = 0
                    while (i + 2 < idx.size) {
                        emit(idx[i].toInt(), idx[i + 1].toInt(), idx[i + 2].toInt()); i += 3
                    }
                }

                VertexMode.TriangleStrip -> {
                    for (i in 0 until idx.size - 2) emit(idx[i].toInt(), idx[i + 1].toInt(), idx[i + 2].toInt())
                }

                VertexMode.TriangleFan   -> {
                    for (i in 1 until idx.size - 1) emit(idx[0].toInt(), idx[i].toInt(), idx[i + 1].toInt())
                }
            }
        } else {
            when (command.vertexMode) {
                VertexMode.Triangles     -> {
                    var i = 0
                    while (i + 2 < vc) {
                        emit(i, i + 1, i + 2); i += 3
                    }
                }

                VertexMode.TriangleStrip -> {
                    for (i in 0 until vc - 2) emit(i, i + 1, i + 2)
                }

                VertexMode.TriangleFan   -> {
                    for (i in 1 until vc - 1) emit(0, i, i + 1)
                }
            }
        }
        if (count < 9) return
        MinecraftGuiTriangles.ensureCompiled()
        BlendPipelines.ensureCompiled()
        sink.addElement(
            GuiTriangleRenderState(
                pose = command.matrix.toMatrix3x2f(),
                colorArgb = -1, // 0xFFFFFFFF;vertexColors 优先,此值仅占位
                scissor = scissor?.toScreenRectangle(),
                vertices = out.copyOf(count),
                blendMode = BlendPipelines.fadeBlendMode(paint.blendMode),
                vertexColors = outColors.copyOf(count / 3),
            )
        )
    }

    /**
     * 把一条矩形绘制转成 [BlitRenderState]。
     *
     * - pose:命令记录时的矩阵快照(列主序 4x4)→ JOML Matrix3x2f;
     * - 坐标:场景 px(密度 1)= GUI 单位,四舍五入为 int;
     * - 颜色:Compose Color → 0xAARRGGBB(alpha 叠加 Paint.alpha);
     * - scissor:命令记录时的裁剪矩形(记录时已换算为屏幕空间,MC scissor 即屏幕坐标)。
     */
    private fun blit(
        matrix: FloatArray,
        clip: Rect?,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        paint: PaintSnapshot,
    ): BlitRenderState {
        // Java record 构造器无参数名,必须使用位置参数
        // alpha 作为透明度:替换/擦除族退化为 SrcOver,颜色按模式解算(见 BlendPipelines.fadeColor)
        val blendPipeline = BlendPipelines.guiFor(BlendPipelines.fadeBlendMode(paint.blendMode))
        return BlitRenderState(
            // blendMode ≠ SrcOver 时选对应 blend 变体 pipeline,否则默认 GUI
            blendPipeline ?: RenderPipelines.GUI,
            TextureSetup.noTexture(),
            matrix.toMatrix3x2f(),
            left.roundToInt(),
            top.roundToInt(),
            right.roundToInt(),
            bottom.roundToInt(),
            0f,
            1f,
            0f,
            1f,
            // 颜色滤镜经 PaintSnapshot.toArgb 应用(alpha + colorFilter),再按模式解算透明度
            BlendPipelines.fadeColor(paint.blendMode, paint.toArgb()),
            clip?.toScreenRectangle(),
        )
    }

    /**
     * 把一条图片绘制命令转成 [BlitRenderState](图片管线)。
     *
     * - 纹理:CPU 像素(0xAARRGGBB)→ [MinecraftImageTextureCache] 上传为
     *   [com.mojang.renderpearl.api.textures.GpuTexture],按位图身份缓存,首次绘制上传一次;
     * - pipeline:[RenderPipelines.GUI_TEXTURED](带纹理 GUI 管线,与纯色 GUI 不同);
     * - UV:归一化(src 矩形 / 纹理尺寸,MC 语义 0..1);
     * - 颜色:官方 drawImage 语义 **不调制颜色** —— 位图内容直出,恒白色调制,
     *   仅 alpha 生效(paint.alpha 叠加;paint.color 恒为黑,是官方 drawImage
     *   的默认画笔色,不可用作调制色,否则纹理 × (0,0,0,α) 全黑)。
     * - dst 坐标:记录时的局部坐标(整型 IntOffset),变换由 pose(命令矩阵 2D 部分)完成,
     *   与纯色 [blit] 同一提交语义。
     */
    private fun blitImage(command: DrawImageRectCommand, clip: Rect?): BlitRenderState {
        val image = command.image
        val texW = image.width
        val texH = image.height
        val u0 = command.srcOffsetX.toFloat() / texW
        val u1 = (command.srcOffsetX + command.srcWidth).toFloat() / texW
        val v0 = command.srcOffsetY.toFloat() / texH
        val v1 = (command.srcOffsetY + command.srcHeight).toFloat() / texH
        // 混合模式:纹理组 blend pipeline(替换/擦除族解算后退化为原版 SrcOver 管线)
        val blendPipeline = BlendPipelines.texturedFor(BlendPipelines.fadeBlendMode(command.paint.blendMode))
        return BlitRenderState(
            blendPipeline ?: RenderPipelines.GUI_TEXTURED,
            MinecraftImageTextureCache.textureSetup(image, command.paint.filterQuality),
            command.matrix.toMatrix3x2f(),
            command.dstOffsetX,
            command.dstOffsetY,
            command.dstOffsetX + command.dstWidth,
            command.dstOffsetY + command.dstHeight,
            u0,
            u1,
            v0,
            v1,
            // 恒白色调制(官方 drawImage 语义:颜色不参与,仅 alpha 生效);
            // 按模式解算 alpha(见 BlendPipelines.fadeColorForTexture)
            BlendPipelines.fadeColorForTexture(
                command.paint.blendMode,
                Color.White.toArgb(command.paint.alpha),
            ),
            clip?.toScreenRectangle(),
        )
    }

    // ── 指纹与矩阵工具(自 MinecraftRenderContext 原样搬移)──────────────────

    /**
     * 命令几何内容指纹(64 位,碰撞概率 ~2^-64 可忽略):
     * 遍历命令参数 + aaScale + Paint(style/strokeWidth/strokeCap),
     * 内容任何变化 → 指纹变化 → 缓存自动失效。
     */
    private fun geometryFingerprint(command: DrawCommand, paint: PaintSnapshot, aaScale: Float): Long {
        var h1 = 1125899906842597L
        var h2 = 31L

        /**
         * 字段级 64 位雪崩(splitmix64 的 fmix),再进多项式折叠。
         *
         * 折叠 `h1 = h1 * 31 + bits` 对字段位是线性的:不先雪崩时,靠后混入的字段只在
         * 低位留下差异,坐标近似的不同几何会算出同一个键 —— 缓存命中会取回另一份几何的
         * 顶点。逐字段雪崩后,键在整个 64 位上互相区分。
         * 必须在**进入折叠之前**逐字段雪崩:折叠后再雪崩无效(雪崩是双射,不减少重复键)。
         */
        fun mixBits(bits: Long) {
            var z = bits
            z = (z xor (z ushr 30)) * -0x40A7B892E31B1A47L
            z = (z xor (z ushr 27)) * -0x6B2FB644ECCEEE15L
            z = z xor (z ushr 31)
            h1 = h1 * 31 + z
            h2 = h2 * 31 + (h1 ushr 1)
        }

        fun mix(v: Float) = mixBits(v.toRawBits().toLong())
        fun mix(i: Int) = mixBits(i.toLong())
        fun mixB(b: Boolean) = mixBits(if (b) 1L else 0L)
        mix(aaScale)
        mix(if (paint.style == PaintingStyle.Fill) 0 else 1)
        mix(paint.strokeWidth)
        mix(
            when (paint.strokeCap) {
                StrokeCap.Butt   -> 0
                StrokeCap.Round  -> 1
                StrokeCap.Square -> 2
                else             -> 0
            }
        )
        // 渐变类型影响 DrawRectCommand 的三角化策略(Linear 走条带细分,
        // Radial/Sweep 走网格细分),必须进缓存指纹,否则同一矩形换 brush
        // 时会复用错误的顶点几何 → 渲染「乱七八糟」。
        mix(
            when (paint.shader) {
                null -> 0
                is LinearGradientShaderData  -> 1
                is RadialGradientShaderData  -> 2
                is SweepGradientShaderData   -> 3
                else                         -> 4
            }
        )
        // 渐变**参数**同样影响三角化:Sink.gradientField 决定填充网格沿哪些等值线切分、
        // 细分到多细(径向看 center/radius/stops,扫描看 center/stops)。只混类型会让
        // 「同一路径换一组同类型 brush」命中同一份顶点几何 → 渐变错位。
        when (val shader = paint.shader) {
            is RadialGradientShaderData -> {
                mix(shader.center.x); mix(shader.center.y); mix(shader.radius)
                mix(
                    when (shader.tileMode) {
                        TileMode.Clamp    -> 0
                        TileMode.Repeated -> 1
                        TileMode.Mirror   -> 2
                        TileMode.Decal    -> 3
                        else              -> 4
                    }
                )
                mix(shader.colors.size)
                shader.colorStops?.let { for (v in it) mix(v) }
            }

            is SweepGradientShaderData  -> {
                mix(shader.center.x); mix(shader.center.y)
                mix(shader.colors.size)
                shader.colorStops?.let { for (v in it) mix(v) }
            }

            else                        -> Unit
        }
        // join/miter/pathEffect 影响描边几何,必须进指纹
        mix(
            when (paint.strokeJoin) {
                StrokeJoin.Miter -> 0
                StrokeJoin.Round -> 1
                StrokeJoin.Bevel -> 2
                else             -> 0
            }
        )
        mix(paint.strokeMiterLimit)
        when (val effect = paint.pathEffect) {
            null                 -> mix(0)
            is DashPathEffect    -> {
                mix(1)
                mix(effect.phase)
                for (v in effect.normalized) mix(v)
            }

            is CornerPathEffect  -> {
                mix(2)
                mix(effect.radius)
            }

            else                 -> mix(3)
        }
        when (command) {
            is DrawCircleCommand    -> {
                mix(1); mix(command.centerX); mix(command.centerY); mix(command.radius)
            }

            is DrawOvalCommand      -> {
                mix(2); mix(command.left); mix(command.top); mix(command.right); mix(command.bottom)
            }

            is DrawArcCommand       -> {
                mix(3); mix(command.left); mix(command.top); mix(command.right); mix(command.bottom)
                mix(command.startAngle); mix(command.sweepAngle); mixB(command.useCenter)
            }

            is DrawRoundRectCommand -> {
                mix(4); mix(command.left); mix(command.top); mix(command.right); mix(command.bottom)
                mix(command.radiusX); mix(command.radiusY)
            }

            is DrawLineCommand      -> {
                mix(5); mix(command.p1x); mix(command.p1y); mix(command.p2x); mix(command.p2y)
            }

            is DrawPathCommand      -> {
                mix(6)
                mixB(command.fillType == PathFillType.EvenOdd)
                for (seg in command.segments) {
                    mix(seg.type.ordinal)
                    mix(seg.points.size)
                    for (v in seg.points) mix(v)
                }
            }

            is DrawPointsCommand    -> {
                mix(7)
                mix(
                    when (command.pointMode) {
                        PointMode.Points  -> 0
                        PointMode.Lines   -> 1
                        PointMode.Polygon -> 2
                        else              -> 0
                    }
                )
                for (p in command.points) {
                    mix(p.x); mix(p.y)
                }
            }

            is DrawRectCommand      -> {
                mix(8); mix(command.left); mix(command.top); mix(command.right); mix(command.bottom)
            }

            else                    -> return 0L // 不缓存(非三角化命令)
        }
        return (h1 shl 1) xor h2
    }

    /** 命令矩阵(列主序 4x4)2D 部分的最大轴缩放 */
    private fun matrixScale(m: FloatArray): Float {
        val scaleX = sqrt(m[0] * m[0] + m[1] * m[1])
        val scaleY = sqrt(m[4] * m[4] + m[5] * m[5])
        return max(scaleX, scaleY)
    }

    private companion object {
        /** 顶点网格内部 coverage 大数(与 GeometryTessellator.OPAQUE 同值) */
        const val OPAQUE_COVERAGE = 1e4f

        /** hairline 特化的设备空间单位矩阵(blitAxisRect 已换算到场景 px) */
        val IDENTITY_MATRIX = FloatArray(16) { i -> if (i % 5 == 0) 1f else 0f }

        /** 调试框颜色:行盒轮廓(绿)/ 基线(红) */
        const val DBG_BOUNDS_COLOR = 0xFF00E676.toInt()
        const val DBG_BASELINE_COLOR = 0xFFFF5252.toInt()
    }
}

/** Paint 快照 → 最终 0xAARRGGBB(alpha 叠加 + 颜色滤镜)。 */
private fun PaintSnapshot.toArgb(): Int = ColorEvaluator.applyColorFilter(color.toArgb(alpha), colorFilter)

