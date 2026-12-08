package moe.forpleuvoir.compose_minecraft.platform.ui.draw

import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.DrawCustomCommand
import androidx.compose.ui.graphics.MinecraftCanvas
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.BlockStateDrawData
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.McBlockPlugin
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.roundToInt

/**
 * 在背景绘制一个 MC 方块(**按 [BlockState]**,含状态变体;可选带方块实体)。
 *
 * 与 [Modifier.minecraftItem] 的区别:物品走 `ItemStack` → item model,方块的状态变体
 * (朝向 / 半砖 / 水logged / multipart 等)在物品形态下全部丢失;本修饰符直接用
 * `BlockModelResolver` 按 [state] 解析状态模型,变体 / multipart / 染色 / 自发光 /
 * cutout·translucent 全部保留。
 *
 * @param state 方块状态
 * @param blockEntity 方块实体实例(可选):提供后额外渲染方块实体内容
 *   (箱子内容 / 告示牌文字 / 旗帜图案 / 头颅 / 床 等)
 * @param rotationX X 轴旋转(**度**);缺省 30°,与 [rotationY] 缺省 225° 合成物品栏方块的经典视角
 * @param rotationY Y 轴旋转(**度**)
 * @param fill 方块 1 格对应的像素占渲染方块边长的比例(缺省 0.625 = 原版 `display.gui` 的 scale)
 * @param offsetY 纵向位移(方块单位,正值上移)
 */
@Stable
fun Modifier.minecraftBlock(
    state: BlockState,
    color: Color = Color.White,
    blockEntity: BlockEntity? = null,
    rotationX: Float = 30f,
    rotationY: Float = 225f,
    fill: Float = 0.625f,
    offsetY: Float = 0f,
): Modifier = this.then(
    MinecraftBlockElement(
        state = state,
        color = color,
        blockEntity = blockEntity,
        rotationX = rotationX,
        rotationY = rotationY,
        fill = fill,
        offsetY = offsetY,
    )
)

private class MinecraftBlockElement(
    private val state: BlockState,
    private val color: Color,
    private val blockEntity: BlockEntity?,
    private val rotationX: Float,
    private val rotationY: Float,
    private val fill: Float,
    private val offsetY: Float,
) : ModifierNodeElement<MinecraftBlockNode>() {

    override fun create(): MinecraftBlockNode =
        MinecraftBlockNode(state, color, blockEntity, rotationX, rotationY, fill, offsetY)

    override fun update(node: MinecraftBlockNode) {
        node.state = state
        node.color = color
        node.blockEntity = blockEntity
        node.rotationX = rotationX
        node.rotationY = rotationY
        node.fill = fill
        node.offsetY = offsetY
        node.invalidateDraw()
    }

    override fun equals(other: Any?): Boolean =
        other is MinecraftBlockElement && other.state == state && other.color == color &&
            other.blockEntity === blockEntity && other.rotationX == rotationX &&
            other.rotationY == rotationY && other.fill == fill && other.offsetY == offsetY

    override fun hashCode(): Int {
        var result = state.hashCode()
        result = 31 * result + color.hashCode()
        result = 31 * result + (blockEntity?.let { System.identityHashCode(it) } ?: 0)
        result = 31 * result + rotationX.hashCode()
        result = 31 * result + rotationY.hashCode()
        result = 31 * result + fill.hashCode()
        result = 31 * result + offsetY.hashCode()
        return result
    }
}

private class MinecraftBlockNode(
    var state: BlockState,
    var color: Color,
    var blockEntity: BlockEntity?,
    var rotationX: Float,
    var rotationY: Float,
    var fill: Float,
    var offsetY: Float,
) : DrawModifierNode, Modifier.Node() {

    override fun ContentDrawScope.draw() {
        val mcCanvas = drawContext.canvas
        if (mcCanvas !is MinecraftCanvas) { drawContent(); return }

        val size = this.size.width.coerceAtMost(this.size.height).roundToInt()
        if (size <= 0) { drawContent(); return }

        val paint = buildPaint(color)

        mcCanvas.drawCommands.add(
            DrawCustomCommand(
                matrix = mcCanvas.currentMatrix.values.copyOf(),
                clip = mcCanvas.currentClip,
                paint = paint.toPaintSnapshot(),
                layer3D = null,
                tag = McBlockPlugin.TAG,
                data = BlockStateDrawData(
                    state = state,
                    size = androidx.compose.ui.unit.IntSize(size, size),
                    blockEntity = blockEntity,
                    color = -1, // 色调色经 paint 传递(与物品/实体一致:节点 buildPaint 已含 color)
                    rotationX = rotationX,
                    rotationY = rotationY,
                    fill = fill,
                    offsetY = offsetY,
                ),
            )
        )

        drawContent()
    }
}
