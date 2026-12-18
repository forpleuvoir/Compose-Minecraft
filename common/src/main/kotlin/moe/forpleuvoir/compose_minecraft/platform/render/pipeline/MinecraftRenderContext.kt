package moe.forpleuvoir.compose_minecraft.platform.render.pipeline

import androidx.compose.ui.graphics.MinecraftCanvas
import moe.forpleuvoir.compose_minecraft.platform.render.backend.CommandDispatcher
import moe.forpleuvoir.compose_minecraft.platform.render.backend.ConnectedLineMerger
import moe.forpleuvoir.compose_minecraft.platform.render.backend.GeometryCache
import moe.forpleuvoir.compose_minecraft.platform.render.backend.GuiStateBackend
import moe.forpleuvoir.compose_minecraft.platform.render.backend.PerspectiveBackend

/**
 * 渲染入口(起为纯编排层):把 [MinecraftCanvas] 录制的绘制命令分派给各渲染后端。
 *
 * - 2D 命令 → [CommandDispatcher] → [GuiStateBackend](GUI 状态,原 render 2D 分支);
 * - 透视命令由 [PerspectiveBackend] 投影，投影前与 2D 共享 [GeometryCache]；
 * - 快照路径(toImageBitmap)由 [GraphicsLayerRasterizer] 经同一 [CommandDispatcher]
 *   分派给 RasterBackend。
 *
 * 内部类:MinecraftCanvas 及其命令模型为 internal,业务代码经 MinecraftComposeScene 使用。
 */
internal class MinecraftRenderContext {

    private val geometry = GeometryCache()
    private val guiBackend = GuiStateBackend(geometry)
    private val perspectiveBackend = PerspectiveBackend(geometry)

    /** 把 [canvas] 中的命令逐条提交到 [sink](像素坐标,场景 1:1 窗口像素) */
    fun render(canvas: MinecraftCanvas, sink: GuiCommandSink) {
        guiBackend.sink = sink
        // 同帧首尾相接的连续 drawLine 先合并为折线(消除逐段 butt 端帽接缝)
        for (command in ConnectedLineMerger.merge(canvas.commands())) {
            if (command.layer3D != null) {
                perspectiveBackend.render(command, sink)
                continue
            }
            CommandDispatcher.dispatch(command, guiBackend)
        }
    }
}
