package moe.forpleuvoir.compose_minecraft.platform.render.backend

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.MinecraftCanvas.DrawCommand
import androidx.compose.ui.graphics.MinecraftCanvas.DrawVerticesCommand
import androidx.compose.ui.graphics.VertexMode
import moe.forpleuvoir.compose_minecraft.platform.render.paint.ColorEvaluator
import moe.forpleuvoir.compose_minecraft.platform.render.paint.toArgb
import moe.forpleuvoir.compose_minecraft.platform.render.pipeline.GuiCommandSink
import moe.forpleuvoir.compose_minecraft.platform.render.renderer.GuiTriangleRenderState
import moe.forpleuvoir.compose_minecraft.platform.render.renderer.MinecraftGuiTriangles
import moe.forpleuvoir.compose_minecraft.platform.render.util.BlendPipelines
import org.joml.Matrix3x2f

/** 局部网格经命令矩阵和图层透视变换后，以屏幕坐标提交。 */
internal class PerspectiveBackend(private val geometry: GeometryCache) {
    fun render(command: DrawCommand, sink: GuiCommandSink) {
        val layer = command.layer3D ?: return
        val paint = command.paint ?: return
        val projection = TriangleProjection(command.matrix, layer)
        val projected = if (command is DrawVerticesCommand) {
            projection.projectVertices(command)
        } else {
            val mesh = geometry.mesh(command) ?: return
            projection.project(mesh.vertices, mesh.vertexColors(paint))
        } ?: return

        MinecraftGuiTriangles.ensureCompiled()
        BlendPipelines.ensureCompiled()
        val argb = ColorEvaluator.applyColorFilter(paint.color.toArgb(paint.alpha), paint.colorFilter)
        sink.addElement(
            GuiTriangleRenderState(
                pose = IDENTITY_MATRIX,
                colorArgb = BlendPipelines.fadeColor(paint.blendMode, argb),
                scissor = null,
                vertices = projected.vertices,
                blendMode = BlendPipelines.fadeBlendMode(paint.blendMode),
                vertexColors = projected.colors,
            )
        )
    }

    private companion object {
        val IDENTITY_MATRIX = Matrix3x2f()
    }
}

internal class ProjectedMesh(val vertices: FloatArray, val colors: IntArray?)

/** 每个提交状态独占投影坐标，局部网格和未裁剪的顶点颜色可跨帧只读共享。 */
internal class TriangleProjection(matrix: FloatArray, private val layer: FloatArray) {
    private val transform = Matrix(matrix)

    /** 直接写入目标数组。任一顶点在相机后方时，整个三角形的写入位置留给下一组顶点。 */
    private fun writeVertex(dst: FloatArray, index: Int, x: Float, y: Float, coverage: Float): Boolean {
        val p = transform.map(Offset(x, y))
        val w = layer[3] * p.x + layer[7] * p.y + layer[15]
        if (w <= 0f) return false
        val iw = 1f / w
        dst[index] = iw * (layer[0] * p.x + layer[4] * p.y + layer[12])
        dst[index + 1] = iw * (layer[1] * p.x + layer[5] * p.y + layer[13])
        dst[index + 2] = coverage
        return true
    }

    fun project(src: FloatArray, colors: IntArray?): ProjectedMesh? {
        val dst = FloatArray(src.size)
        var compactColors: IntArray? = null
        var count = 0
        var i = 0
        while (i + 8 < src.size) {
            if (writeVertex(dst, count, src[i], src[i + 1], src[i + 2]) &&
                writeVertex(dst, count + 3, src[i + 3], src[i + 4], src[i + 5]) &&
                writeVertex(dst, count + 6, src[i + 6], src[i + 7], src[i + 8])
            ) {
                // 首次跨过被剔除的三角形后才需要重排颜色，保留此前的连续前缀。
                if (colors != null && count != i) {
                    if (compactColors == null) compactColors = colors.copyOf()
                    colors.copyInto(compactColors, count / 3, i / 3, i / 3 + 3)
                }
                count += 9
            }
            i += 9
        }
        return finish(dst, compactColors ?: colors, count)
    }

    fun projectVertices(command: DrawVerticesCommand): ProjectedMesh? {
        val positions = command.positions
        val indices = command.indices
        val size = if (indices.isEmpty()) positions.size / 2 else indices.size
        if (size < 3 || positions.size < 6) return null
        val triangles = if (command.vertexMode == VertexMode.Triangles) size / 3 else size - 2
        val dst = FloatArray(triangles * 9)
        val colors = IntArray(triangles * 3)
        val paint = command.paint
        var count = 0

        fun index(i: Int) = if (indices.isEmpty()) i else indices[i].toInt()

        fun write(i: Int, offset: Int): Boolean {
            val v = index(i)
            if (!writeVertex(dst, count + offset, positions[v * 2], positions[v * 2 + 1], OPAQUE_COVERAGE)) return false
            val argb = ColorEvaluator.applyColorFilter(
                ColorEvaluator.scaleAlpha(command.colors[v], paint.alpha), paint.colorFilter,
            )
            colors[(count + offset) / 3] = BlendPipelines.fadeColor(paint.blendMode, argb)
            return true
        }

        for (i in 0 until triangles) {
            val base = if (command.vertexMode == VertexMode.Triangles) i * 3 else i
            val first = if (command.vertexMode == VertexMode.TriangleFan) 0 else base
            if (write(first, 0) && write(base + 1, 3) && write(base + 2, 6)) count += 9
        }
        return finish(dst, colors, count)
    }

    private fun finish(dst: FloatArray, colors: IntArray?, count: Int): ProjectedMesh? = when (count) {
        0 -> null
        dst.size -> ProjectedMesh(dst, colors)
        else -> ProjectedMesh(dst.copyOf(count), colors?.copyOf(count / 3))
    }

    private companion object {
        const val OPAQUE_COVERAGE = 1e4f
    }
}
