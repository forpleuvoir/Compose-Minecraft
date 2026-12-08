package moe.forpleuvoir.compose_minecraft.platform.render.plugins

import androidx.compose.ui.unit.IntSize
import moe.forpleuvoir.compose_minecraft.platform.render.CustomDrawContext
import moe.forpleuvoir.compose_minecraft.platform.render.MinecraftRenderPlugin
import moe.forpleuvoir.compose_minecraft.platform.render.paint.toArgb
import moe.forpleuvoir.compose_minecraft.platform.render.state.BlockPipKey
import moe.forpleuvoir.compose_minecraft.platform.render.state.BlockRenderState
import moe.forpleuvoir.compose_minecraft.platform.render.toMatrix3x2f
import moe.forpleuvoir.compose_minecraft.platform.render.toScreenRectangle
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.block.BlockModelRenderState
import net.minecraft.client.renderer.block.BlockModelResolver
import net.minecraft.client.renderer.block.model.BlockDisplayContext
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import net.minecraft.util.RandomSource
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf

/**
 * 方块渲染数据:经 [BlockRenderState] 提交,渲染器 prepare 阶段离屏 PIP 渲染。
 *
 * @param state 方块状态(**含状态变体** —— 朝向 / 半砖 / 水logged / multipart 等全部保留)
 * @param size 目标尺寸(像素)
 * @param blockEntity 方块实体实例(可选):提供后额外渲染方块实体内容
 *   (箱子内容 / 告示牌文字 / 旗帜图案 / 头颅 / 床 等)。**必须能取到 Level** ——
 *   多数方块实体渲染器的 `extractRenderState` 会读 `getLevel()`;
 *   实例没有 Level 时本插件会尝试挂 `mc.level`,仍取不到则**只画方块模型**(静默跳过实体部分)。
 * @param color 色调色(0xAARRGGBB),-1 = 取 paint,再无则白(不调制)
 * @param rotationX X 轴旋转(度,正 = 前倾);与 [rotationY] 合成物品栏方块的经典 30°/225° 视角
 * @param rotationY Y 轴旋转(度)
 * @param fill 方块 1 格对应的像素占 [size] 的比例(缺省 0.625 = 原版 `display.gui` 的 scale)
 * @param offsetY 纵向位移(方块单位,正值上移)
 */
data class BlockStateDrawData(
    val state: BlockState,
    val size: IntSize,
    val blockEntity: BlockEntity? = null,
    val color: Int = -1,
    val rotationX: Float = 30f,
    val rotationY: Float = 225f,
    val fill: Float = 0.625f,
    val offsetY: Float = 0f,
)

/**
 * 内置方块插件:把 `BlockState` 经 [BlockRenderState] 提交到 Compose 1:1 像素管线,
 * 由 `ComposeBlockRenderer` 离屏 PIP 渲染后 blit。与 [McItemPlugin] / [McEntityPlugin]
 * 同通道(不经 `GuiGraphicsExtractor`,避开其 guiScale 管线)。
 *
 * ## 与物品通道的区别
 *
 * 物品走 `ItemStack` → **item model**,方块的状态变体在物品形态下全部丢失
 * (「只能渲染物品的方块」)。本插件直接用 `BlockModelResolver` 按 `BlockState` 解析
 * 状态模型,变体 / multipart / 染色 / 自发光 / cutout·translucent 全部保留。
 *
 * TAG: [Identifier]("compose_minecraft", "block")
 */
object McBlockPlugin : MinecraftRenderPlugin {

    val TAG: Identifier = Identifier.fromNamespaceAndPath("compose_minecraft", "block")

    /**
     * 方块模型解析器。
     *
     * 平台适配点:`Minecraft.getBlockModelResolver()` **只在 NeoForge 侧存在**
     * (Fabric/Loom 的 26.3 `Minecraft` 没有该 getter),故这里自行构造。
     * `BlockModelResolver` 只持有 [net.minecraft.client.resources.model.ModelManager]
     * 引用、每次 `update` 现取 `getBlockModelSet()`,资源重载后依然有效,可长期持有。
     *
     * lazy:本 object 在 `MinecraftRenderPlugins.init` 里被注册,那时 `Minecraft.getInstance()`
     * 可能还没就绪。
     */
    private val blockModelResolver: BlockModelResolver by lazy {
        BlockModelResolver(Minecraft.getInstance().modelManager)
    }

    override fun onDraw(tag: Identifier, data: Any?, context: CustomDrawContext): Boolean {
        if (tag != TAG) return false
        val dd = data as? BlockStateDrawData ?: return false
        if (dd.size.width <= 0 || dd.size.height <= 0) return false

        // 解析方块状态模型(每次绘制 fresh:BlockModelResolver.update 会先 clear 传入的 state)
        val modelState = BlockModelRenderState()
        blockModelResolver.update(modelState, dd.state, BlockDisplayContext.create())

        val beState = dd.blockEntity?.let { extractBlockEntityState(it) }

        // 三者全空才跳过:流体方块的 modelState 恒为空(流体走渲染器的 FluidRenderer 旁路)
        if (modelState.isEmpty && beState == null && dd.state.fluidState.isEmpty) return false

        // 调制色:data 优先,其次 paint,无则 -1(白色不调制)
        val color = if (dd.color != -1) dd.color
        else context.paint?.let { p -> p.color.toArgb(p.alpha) } ?: -1

        // 与 drawEntity 同款合成顺序:rotateX 再 rotateY(顶点先绕 Y 自转、再绕 X 前倾)
        val rotation = Quaternionf().rotateX(Math.toRadians(dd.rotationX.toDouble()).toFloat())
            .rotateY(Math.toRadians(dd.rotationY.toDouble()).toFloat())

        val scale = dd.size.width.coerceAtMost(dd.size.height) * dd.fill

        context.sink.addBlock(
            BlockRenderState(
                pose = context.matrix.toMatrix3x2f(),
                blockModelRenderState = modelState,
                blockEntityRenderState = beState,
                x = 0,
                y = 0,
                size = dd.size,
                color = color,
                scissorArea = context.scissor?.toScreenRectangle(),
                rotation = rotation,
                scale = scale,
                offsetY = dd.offsetY,
                identityKey = BlockPipKey(
                    state = dd.state,
                    size = dd.size,
                    rotationX = dd.rotationX,
                    rotationY = dd.rotationY,
                    fill = dd.fill,
                    offsetY = dd.offsetY,
                    blockEntityKey = dd.blockEntity?.let { System.identityHashCode(it) },
                ),
                blockState = dd.state,
                animated = isAnimated(dd.state),
            )
        )
        return true
    }

    /**
     * 该方块状态是否含**动画纹理**(需逐帧重绘离屏纹理,否则停在第一帧)。
     *
     * 唯一判定口径:`TextureAtlasSprite.isAnimated()` —— 流体材质与方块模型材质
     * 都问同一个问题("这张图集贴图是不是多帧动画"),不搞两套语义。
     *
     * 两条来源,分别查:
     * - **流体**:`FluidStateModelSet.get(fluidState)` 的 still / flowing / overlay 材质
     *   都是图集动画(`water_still` / `lava_flow` 等)。流体不吃 `BlockStateModelSet`
     *   (那边恒为 missing model),必须单独判;
     * - **方块模型**:`BlockStateModel.collectParts` 拿到的每个 part 的全部 quad,
     *   逐个看 `materialInfo().sprite().isAnimated()`(火焰 / 海晶灯闪烁 / 传送门等)。
     *
     * 为什么不走 `BlockStateModel.materialFlags()` / `hasMaterialFlag(int)`:
     * 这两个 API 在编译类路径上标了废弃,而它们聚合的正是
     * `BakedQuad.FLAG_ANIMATED`(即"quad 的 sprite 是动画的")。直接问 sprite
     * 既避开那两个废弃入口,也让判定口径和流体那条完全一致。
     *
     * `collectParts` 的废弃标注**不在 Minecraft 本体里** —— 对 Loom merged jar
     * `javap -v` 复核,`BlockStateModel.collectParts` 没有任何 `Deprecated` 属性;
     * 标注来自上层类路径包装。它是拿 `BlockStateModelPart` 的唯一公开途径
     * (`BlockModelRenderState.setupModel` 是**填充方**用的:会 `clear()` 并返回
     * 内部 list,调它会把已解析的 parts 清空,不能拿来读),原版
     * `BlockModelResolver.update` 走的也是同一个方法。故这里定向 suppress。
     *
     * `BlockModelRenderState` 本身**没有**动画自述(它不持 `MaterialInfo`),
     * 所以判定只能回到模型集,不能从已解析的 render state 上读。
     */
    @Suppress("DEPRECATION")
    private fun isAnimated(state: BlockState): Boolean {
        val modelManager = Minecraft.getInstance().modelManager
        val fluidState = state.fluidState
        if (!fluidState.isEmpty) {
            val fluidModel = modelManager.fluidStateModelSet.get(fluidState)
            if (fluidModel.stillMaterial().sprite().isAnimated() ||
                fluidModel.flowingMaterial().sprite().isAnimated() ||
                fluidModel.overlayMaterial()?.sprite()?.isAnimated() == true
            ) return true
        }
        val model = modelManager.blockStateModelSet.get(state)
        val parts = mutableListOf<BlockStateModelPart>()
        model.collectParts(RandomSource.create(QUAD_SEED), parts)
        return parts.any { part ->
            // 只遍历六个方向,与原版 BlockModelFeatureRenderer.DIRECTIONS 一致
            // (`Direction.values()`,不含 null)—— 原版不画的 quad 不必参与判定。
            Direction.entries.any { direction ->
                part.getQuads(direction).any { it.materialInfo().sprite().isAnimated() }
            }
        }
    }

    /**
     * `collectParts` 的随机源种子。模型解析不受随机影响(权重变体也只会选同一个),
     * 判定动画只关心"有没有动画贴图",固定种子即可。
     */
    private val QUAD_SEED: Long = 0L

    /**
     * 抽取方块实体渲染状态。
     *
     * **不走 `BlockEntityRenderDispatcher.tryExtractRenderState`** —— 它会按世界语义
     * 过滤掉 GUI 预览需要的东西:`!hasLevel()` 直接返回 null、`shouldRender` 按世界相机
     * 距离裁剪、`isGloballyRendered` 必须与 `shouldRenderOffScreen()` 一致。
     * 这里手工走 `getRenderer` → `createRenderState` → `extractRenderState`,
     * 相机位置取**方块自身中心**(不裁剪、LOD 判定恒通过)。
     *
     * **Level 不是必需的**:原版 `BlockEntityRenderState.extractBase` 在 `getLevel() == null`
     * 时回退满亮(15728880),`ChestRenderer` 等也显式处理无 Level(退化为单块箱、
     * 朝向 SOUTH)。有世界就挂上(`setLevel`,**就地修改调用方实例**),让双块合并等
     * 世界相关逻辑生效;没有就直接抽。个别渲染器若仍假定有 Level 而抛异常,
     * 这里吞掉并只画方块模型 —— GUI 预览不该因此崩屏。
     */
    private fun extractBlockEntityState(blockEntity: BlockEntity): BlockEntityRenderState? {
        val mc = Minecraft.getInstance()
        if (!blockEntity.hasLevel()) {
            mc.level?.let { blockEntity.setLevel(it) }
        }
        val renderer = mc.blockEntityRenderDispatcher
            .getRenderer<BlockEntity, BlockEntityRenderState>(blockEntity) ?: return null
        return try {
            val state = renderer.createRenderState()
            renderer.extractRenderState(blockEntity, state, 0f, Vec3.atCenterOf(blockEntity.blockPos), null)
            state
        } catch (t: Throwable) {
            if (!warnedBlockEntityFailure) {
                warnedBlockEntityFailure = true
                println("[compose_minecraft] 方块实体渲染状态抽取失败,仅画方块模型: ${t::class.simpleName}: ${t.message}")
            }
            null
        }
    }

    /** 抽取失败只提示一次,避免每帧刷日志。 */
    private var warnedBlockEntityFailure = false
}
