package moe.forpleuvoir.compose_minecraft.platform.render.state

import androidx.compose.ui.unit.IntSize
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.renderer.block.BlockModelRenderState
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import net.minecraft.client.renderer.state.gui.ScreenArea
import net.minecraft.world.level.block.state.BlockState
import org.joml.Matrix3x2f
import org.joml.Quaternionf

/**
 * 方块离屏渲染器的缓存 key。
 *
 * `BlockState` 在原版是 interned 单例(`Blocks.X.defaultBlockState()` / `setValue` 返回同一实例),
 * 故可直接参与相等比较;尺寸 / 旋转 / fill / 位移各持一张纹理,避免来回 resize。
 * [blockEntityKey] 用实例标识而非相等比较 —— 两个内容不同的箱子必须各持纹理。
 */
data class BlockPipKey(
    val state: BlockState,
    val size: IntSize,
    val rotationX: Float,
    val rotationY: Float,
    val fill: Float,
    val offsetY: Float,
    val blockEntityKey: Int? = null,
)

/**
 * 方块渲染状态:携带由 `BlockModelResolver` 解析出的 [BlockModelRenderState]
 * 与可选的 [BlockEntityRenderState],由渲染器在 prepare 阶段离屏 PIP 渲染后 blit。
 *
 * ## 与 [ItemRenderState] 的区别
 *
 * 物品走 `ItemStack` → 物品模型,拿到的是 **item model**(`blockitem` 的物品模型),
 * 方块的状态变体(朝向 / 半砖 / 水logged / multipart 等)在物品形态下全部丢失。
 * 本状态直接吃 `BlockState`,由 `BlockModelResolver` 解析状态模型,故变体完整保留;
 * 配合 [blockEntityRenderState] 还能带上方块实体内容(箱子内容 / 告示牌文字 /
 * 旗帜图案 / 头颅 / 床 等)。
 *
 * public —— 外部 mod 可构造,经 `GuiCommandSink.addBlock` 提交。
 *
 * @param blockModelRenderState 已 `update` 过的方块模型渲染状态(每次绘制 fresh)
 * @param blockEntityRenderState 方块实体渲染状态;null = 只画方块模型
 * @param rotation 整体旋转(绕方块中心);缺省 = 物品栏方块的经典 30°/225° 视角
 * @param scale 方块 1 单位(1 格)对应的像素数;缺省 `size × 0.625`(原版 `display.gui` 的 scale)
 * @param offsetY 纵向位移(方块单位,正值上移)
 * @param identityKey 离屏渲染器缓存 key;缺省由调用方按 `BlockState` + 旋转 + 尺寸拼装
 */
class BlockRenderState(
    val pose: Matrix3x2f,
    val blockModelRenderState: BlockModelRenderState,
    val blockEntityRenderState: BlockEntityRenderState?,
    val x: Int,
    val y: Int,
    val size: IntSize,
    val color: Int = -1,
    val scissorArea: ScreenRectangle? = null,
    val rotation: Quaternionf = Quaternionf(),
    val scale: Float = size.width * 0.625f,
    val offsetY: Float = 0f,
    val identityKey: Any? = null,
    /**
     * 原始方块状态。**流体方块(水 / 岩浆 / 模组自定义流体)必须提供** ——
     * `BlockModelResolver` 走的 `BlockModelSet` 不含流体,流体由渲染器另走
     * `FluidStateModelSet` + `FluidRenderer` 旁路;null = 只画方块模型。
     */
    val blockState: BlockState? = null,
    /**
     * 纹理是否需要逐帧重绘。
     *
     * 真 = 模型里有**动画纹理**(`BakedQuad.FLAG_ANIMATED`)或流体材质是动画的
     * (水 / 岩浆的 still·flowing·overlay 材质都是多帧图集动画)。
     * 这类方块的离屏纹理**不能跨帧复用**,否则画面停在第一帧 —— 与
     * [ItemRenderState] 的 `ItemStackRenderState.isAnimated()` 同语义。
     *
     * 方块模型本身没有「是否动画」的自述字段(它不持 `MaterialInfo` 的聚合标志),
     * 故由提交方([moe.forpleuvoir.compose_minecraft.platform.render.plugins.McBlockPlugin])
     * 从 `ModelManager` 的 `BlockStateModelSet` / `FluidStateModelSet` 判定后填入。
     */
    val animated: Boolean = false,
) : ScreenArea {

    /** 经 pose 变换 + scissor 相交(与 [ItemRenderState.calculateBounds] 同语义)。 */
    private val bounds: ScreenRectangle = run {
        val transformed = ScreenRectangle(x, y, size.width, size.height).transformMaxBounds(pose)
        scissorArea?.intersection(transformed) ?: transformed
    }

    override fun bounds(): ScreenRectangle = bounds

    override fun toString(): String =
        "BlockRenderState(pose=$pose, x=$x, y=$y, size=$size, color=$color, scale=$scale)"
}
