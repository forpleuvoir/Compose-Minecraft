package moe.forpleuvoir.compose_minecraft.platform.render.backend

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.MinecraftCanvas.*
import androidx.compose.ui.graphics.MinecraftCanvas.DrawCommand
import moe.forpleuvoir.compose_minecraft.platform.render.paint.ColorEvaluator
import moe.forpleuvoir.compose_minecraft.platform.render.paint.GradientField
import moe.forpleuvoir.compose_minecraft.platform.render.renderer.GeometryTessellator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** 每个场景持有一份局部网格。投影矩阵和位置不改变局部轮廓，缩放影响抗锯齿带宽。 */
internal class GeometryCache {
    private val sink = GeometryTessellator.Sink()
    private val meshes = LinkedHashMap<Long, LocalMesh>(64, 0.75f, true)
    private var cachedVertices = 0

    fun mesh(cmd: DrawCommand): LocalMesh? {
        val paint = cmd.paint ?: return null
        val scale = matrixScale(cmd.matrix)
        // 透视后端的实心四边形仅需两个三角形。非线性渐变保留内部采样点。
        val useQuad = cmd.layer3D != null && paint.style == PaintingStyle.Fill &&
            (cmd is DrawRectCommand || cmd is DrawRoundRectCommand && cmd.radiusX <= 1f && cmd.radiusY <= 1f) &&
            paint.shader !is RadialGradientShaderData && paint.shader !is SweepGradientShaderData
        val key = geometryFingerprint(cmd, paint, scale, useQuad) ?: return null
        meshes[key]?.let { return it }

        sink.aaScale = scale
        sink.gradientField = GradientField.of(paint.shader)
        sink.clear()
        when {
            useQuad && cmd is DrawRectCommand -> quad(cmd.left, cmd.top, cmd.right, cmd.bottom)
            useQuad && cmd is DrawRoundRectCommand -> quad(cmd.left, cmd.top, cmd.right, cmd.bottom)
            else -> tessellate(cmd, paint)
        }
        val count = sink.vertexCount
        if (count < 3) return null
        val mesh = LocalMesh(sink.toArray())
        if (count > MAX_VERTICES) return mesh
        while (meshes.size >= MAX_MESHES || cachedVertices + count > MAX_VERTICES) {
            val oldest = meshes.values.iterator()
            cachedVertices -= oldest.next().vertices.size / 3
            oldest.remove()
        }
        meshes[key] = mesh
        cachedVertices += count
        return mesh
    }

    private fun quad(l: Float, t: Float, r: Float, b: Float) {
        sink.quad(l, t, r, t, r, b, l, b)
    }

    private fun LinearGradientShaderData.isHorizontal() = abs(to.x - from.x) >= abs(to.y - from.y)

    private fun tessellate(cmd: DrawCommand, paint: PaintSnapshot) {
        when (cmd) {
            is DrawRectCommand -> {
                val shader = paint.shader
                if (shader is LinearGradientShaderData && paint.style == PaintingStyle.Fill) {
                    val segments = (shader.colors.size - 1).coerceIn(1, 32)
                    val horizontal = shader.isHorizontal()
                    for (i in 0 until segments) {
                        if (horizontal) {
                            val width = cmd.right - cmd.left
                            quad(cmd.left + width * i / segments, cmd.top, cmd.left + width * (i + 1) / segments, cmd.bottom)
                        } else {
                            val height = cmd.bottom - cmd.top
                            quad(cmd.left, cmd.top + height * i / segments, cmd.right, cmd.top + height * (i + 1) / segments)
                        }
                    }
                } else {
                    GeometryTessellator.roundRect(
                        cmd.left, cmd.top, cmd.right, cmd.bottom, 0f, 0f,
                        fill = paint.style == PaintingStyle.Fill,
                        strokeWidth = paint.strokeWidth,
                        sink = sink,
                        join = paint.strokeJoin,
                        miterLimit = paint.strokeMiterLimit,
                        pathEffect = paint.pathEffect,
                    )
                }
            }

            is DrawRoundRectCommand -> GeometryTessellator.roundRect(
                cmd.left, cmd.top, cmd.right, cmd.bottom,
                cmd.radiusX, cmd.radiusY,
                fill = paint.style == PaintingStyle.Fill,
                strokeWidth = paint.strokeWidth,
                sink = sink,
                join = paint.strokeJoin,
                miterLimit = paint.strokeMiterLimit,
                pathEffect = paint.pathEffect,
            )

            is DrawOvalCommand -> GeometryTessellator.oval(
                cmd.left, cmd.top, cmd.right, cmd.bottom,
                fill = paint.style == PaintingStyle.Fill,
                strokeWidth = paint.strokeWidth,
                sink = sink,
                join = paint.strokeJoin,
                miterLimit = paint.strokeMiterLimit,
                pathEffect = paint.pathEffect,
            )

            is DrawCircleCommand -> GeometryTessellator.circle(
                cmd.centerX, cmd.centerY, cmd.radius,
                fill = paint.style == PaintingStyle.Fill,
                strokeWidth = paint.strokeWidth,
                sink = sink,
                join = paint.strokeJoin,
                miterLimit = paint.strokeMiterLimit,
                pathEffect = paint.pathEffect,
            )

            is DrawArcCommand -> GeometryTessellator.arc(
                cmd.left, cmd.top, cmd.right, cmd.bottom,
                cmd.startAngle, cmd.sweepAngle, cmd.useCenter,
                cap = paint.strokeCap,
                fill = paint.style == PaintingStyle.Fill,
                strokeWidth = paint.strokeWidth,
                sink = sink,
                join = paint.strokeJoin,
                miterLimit = paint.strokeMiterLimit,
                pathEffect = paint.pathEffect,
            )

            is DrawLineCommand -> GeometryTessellator.line(
                cmd.p1x, cmd.p1y, cmd.p2x, cmd.p2y,
                paint.strokeWidth,
                paint.strokeCap,
                sink = sink,
                join = paint.strokeJoin,
                miterLimit = paint.strokeMiterLimit,
                pathEffect = paint.pathEffect,
            )

            is DrawPathCommand -> GeometryTessellator.path(
                cmd.segments,
                fillType = cmd.fillType,
                fill = paint.style == PaintingStyle.Fill,
                strokeWidth = paint.strokeWidth,
                cap = paint.strokeCap,
                sink = sink,
                join = paint.strokeJoin,
                miterLimit = paint.strokeMiterLimit,
                pathEffect = paint.pathEffect,
            )

            is DrawPointsCommand -> GeometryTessellator.points(
                cmd.pointMode, cmd.points,
                paint.strokeWidth,
                paint.strokeCap,
                sink = sink,
                join = paint.strokeJoin,
                miterLimit = paint.strokeMiterLimit,
                pathEffect = paint.pathEffect,
            )
        }
    }

    private fun geometryFingerprint(command: DrawCommand, paint: PaintSnapshot, aaScale: Float, quad: Boolean): Long? {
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
        mixB(quad)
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
            is LinearGradientShaderData -> {
                if (command is DrawRectCommand && !quad) {
                    mix(shader.colors.size)
                    mixB(shader.isHorizontal())
                }
            }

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
                mix(effect.normalized.size)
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

            else -> return null
        }
        return (h1 shl 1) xor h2
    }

    private companion object {
        const val MAX_MESHES = 1024
        // 每顶点 3 个 Float 和至多 1 个 ARGB，顶点及颜色数组总计至多 16 MiB。
        const val MAX_VERTICES = 1 shl 20
    }
}

/** 已提交的渲染状态可能仍持有数组，换色时只替换引用。 */
internal class LocalMesh(val vertices: FloatArray) {
    private var gradient: GradientKey? = null
    private var colors: IntArray? = null

    fun vertexColors(paint: PaintSnapshot): IntArray? {
        val shader = paint.shader ?: return null
        // 颜色矩阵可原地修改。带滤镜的命令直接按本帧参数采样。
        if (paint.colorFilter != null) {
            return ColorEvaluator.gradientVertexColors(shader, vertices, paint.alpha, paint.colorFilter)
        }
        // 径向和扫描渐变的空间参数已包含在网格指纹中。线性渐变的端点只影响采样。
        val key = when (shader) {
            is LinearGradientShaderData -> GradientKey(
                shader.colors, shader.colorStops, paint.alpha, shader.from, shader.to, shader.tileMode,
            )
            is RadialGradientShaderData -> GradientKey(shader.colors, shader.colorStops, paint.alpha)
            is SweepGradientShaderData -> GradientKey(shader.colors, shader.colorStops, paint.alpha)
            else -> return ColorEvaluator.gradientVertexColors(shader, vertices, paint.alpha, null)
        }
        if (key != gradient) {
            colors = ColorEvaluator.gradientVertexColors(shader, vertices, paint.alpha, null)
            gradient = key.copy(colors = key.colors.toList(), stops = key.stops?.toList())
        }
        return colors
    }

    private data class GradientKey(
        val colors: List<Color>,
        val stops: List<Float>?,
        val alpha: Float,
        val from: Offset = Offset.Zero,
        val to: Offset = Offset.Zero,
        val tileMode: TileMode = TileMode.Clamp,
    )
}

internal fun matrixScale(m: FloatArray): Float {
    val scaleX = sqrt(m[0] * m[0] + m[1] * m[1])
    val scaleY = sqrt(m[4] * m[4] + m[5] * m[5])
    return max(scaleX, scaleY)
}
