package moe.forpleuvoir.compose_minecraft.platform.ui.draw

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.recordCustomDraw
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.mojang.renderpearl.api.textures.FilterMode
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.EntityDrawData
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.ItemStackDrawData
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.BlockStateDrawData
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.McBlockPlugin
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.McEntityPlugin
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.McItemPlugin
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.Corner
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.McTexturePlugin
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.SpriteDrawData
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.TextureDrawData
import moe.forpleuvoir.compose_minecraft.platform.render.plugins.UVMapping
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import org.joml.Quaternionf
import kotlin.math.roundToInt

/**
 * 在 [DrawScope] 中绘制一个 MC 原生纹理。
 */
fun DrawScope.drawMinecraftTexture(
    textureId: Identifier,
    size: Size = this.size,
    color: Color = Color.White,
    pipeline: RenderPipeline = RenderPipelines.GUI_TEXTURED,
    filterMode: FilterMode? = null,
    uv: UVMapping = UVMapping.Full,
    corner: Corner = Corner.Unspecified,
    tileSize: IntSize? = null,
) {
    drawIntoCanvas { canvas ->
        canvas.recordCustomDraw(
            McTexturePlugin.TAG,
            TextureDrawData(
                textureId = textureId,
                size = size.toIntSize(),
                pipeline = pipeline,
                filterMode = filterMode,
                uv = uv,
                corner = corner,
                tileSize = tileSize,
            ),
            buildPaint(color),
            null
        )
    }
}

/**
 * 在 [DrawScope] 中绘制一个 MC 原版 GUI atlas 精灵图:经 [McTexturePlugin] 的
 * [SpriteDrawData] 分支按原版 `GuiSpriteScaling` 缩放(stretch / tile / nine_slice,
 * 由 sprite 元数据决定)。[size] 默认取当前 [DrawScope] 尺寸;[color] 为调制色。
 */
fun DrawScope.drawMinecraftSprite(
    location: Identifier,
    size: Size = this.size,
    color: Color = Color.White,
    pipeline: RenderPipeline = RenderPipelines.GUI_TEXTURED,
) {
    drawIntoCanvas { canvas ->
        canvas.recordCustomDraw(
            McTexturePlugin.TAG,
            SpriteDrawData(
                location = location,
                size = size.toIntSize(),
                pipeline = pipeline,
            ),
            buildPaint(color),
            null
        )
    }
}

/**
 * 在 [DrawScope] 中绘制一个 MC 物品。
 */
fun DrawScope.drawItemStack(
    stack: ItemStack,
    size: Float = this.size.width.coerceAtMost(this.size.height),
    color: Color = Color.White,
    level: Level? = null,
    player: Player? = null,
    seed: Int = 0,
) {
    val s = size.roundToInt().coerceAtLeast(1)
    drawIntoCanvas { canvas ->
        canvas.recordCustomDraw(
            McItemPlugin.TAG,
            ItemStackDrawData(stack, IntSize(s, s), level, player, seed),
            buildPaint(color),
            null
        )
    }
}

/**
 * 在 [DrawScope] 中绘制一个 MC 实体。
 */
fun DrawScope.drawEntity(
    entity: Entity,
    size: Float = this.size.width.coerceAtMost(this.size.height),
    color: Color = Color.White,
    rotationX: Float = 0f,
    rotationY: Float = 0f,
    fill: Float = 0.85f,
    offsetY: Float = 0f,
    cameraAngle: Quaternionf? = null,
    renderState: EntityRenderState? = null,
    rotation: Quaternionf? = null,
) {
    drawIntoCanvas { canvas ->
        canvas.recordCustomDraw(
            McEntityPlugin.TAG,
            EntityDrawData(entity, size.roundToInt(), rotationX = rotationX, rotationY = rotationY, fill = fill, offsetY = offsetY, cameraAngle = cameraAngle, renderState = renderState, rotation = rotation),
            buildPaint(color),
            null
        )
    }
}

/**
 * 在 [DrawScope] 中绘制一个 MC 方块(**按 [BlockState]**,含状态变体)。
 *
 * 与 [drawItemStack] 的区别:物品走 `ItemStack` → item model,方块的状态变体
 * (朝向 / 半砖 / 水logged / multipart 等)在物品形态下全部丢失;本函数直接用
 * `BlockModelResolver` 按 [state] 解析状态模型,变体 / multipart / 染色 / 自发光 /
 * cutout·translucent 全部保留。
 *
 * @param state 方块状态(如 `Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH)`)
 * @param blockEntity 方块实体实例(可选):提供后额外渲染方块实体内容(箱子内容 /
 *   告示牌文字 / 旗帜图案 / 头颅 / 床 等)。实例没有 Level 时会尝试挂 `mc.level`,
 *   仍取不到则只画方块模型。
 * @param rotationX X 轴旋转(度);缺省 30°,与 [rotationY] 缺省 225° 合成物品栏方块的经典视角
 * @param rotationY Y 轴旋转(度)
 * @param fill 方块 1 格对应的像素占 [size] 的比例(缺省 0.625 = 原版 `display.gui` 的 scale)
 * @param offsetY 纵向位移(方块单位,正值上移)
 */
fun DrawScope.drawBlockState(
    state: BlockState,
    size: Float = this.size.width.coerceAtMost(this.size.height),
    color: Color = Color.White,
    blockEntity: BlockEntity? = null,
    rotationX: Float = 30f,
    rotationY: Float = 225f,
    fill: Float = 0.625f,
    offsetY: Float = 0f,
) {
    val s = size.roundToInt().coerceAtLeast(1)
    drawIntoCanvas { canvas ->
        canvas.recordCustomDraw(
            McBlockPlugin.TAG,
            BlockStateDrawData(
                state = state,
                size = IntSize(s, s),
                blockEntity = blockEntity,
                rotationX = rotationX,
                rotationY = rotationY,
                fill = fill,
                offsetY = offsetY,
            ),
            buildPaint(color),
            null
        )
    }
}

// ── Composable 便捷函数 ───────────────────────────────────────────

@Composable
fun MinecraftTexture(
    textureId: Identifier,
    modifier: Modifier = Modifier,
    size: DpSize = DpSize(16.dp, 16.dp),
) {
    Canvas(modifier.size(size)) {
        drawMinecraftTexture(textureId, this.size)
    }
}

/**
 * MC 原版 GUI atlas 精灵图(原版 `GuiSpriteScaling` stretch / tile / nine_slice 缩放,
 * 经 [McTexturePlugin])。
 */
@Composable
fun MinecraftSprite(
    location: Identifier,
    modifier: Modifier = Modifier,
    size: DpSize = DpSize(16.dp, 16.dp),
) {
    Canvas(modifier.size(size)) {
        drawMinecraftSprite(location, this.size)
    }
}

@Composable
fun MinecraftItem(
    stack: ItemStack,
    modifier: Modifier = Modifier,
    size: DpSize = DpSize(64.dp, 64.dp),
    level: Level? = null,
    player: Player? = null,
    seed: Int = 0,
) {
    Canvas(modifier.size(size)) {
        drawItemStack(
            stack,
            this.size.width.coerceAtMost(this.size.height),
            level = level,
            player = player,
            seed = seed,
        )
    }
}

@Composable
fun MinecraftEntity(
    entity: Entity,
    modifier: Modifier = Modifier,
    size: DpSize = DpSize(48.dp, 64.dp),
    rotationX: Float = 0f,
    rotationY: Float = 0f,
    fill: Float = 0.85f,
    offsetY: Float = 0f,
    cameraAngle: Quaternionf? = null,
) {
    Canvas(modifier.size(size)) {
        drawEntity(
            entity,
            this.size.width.coerceAtMost(this.size.height),
            rotationX = rotationX,
            rotationY = rotationY,
            fill = fill,
            offsetY = offsetY,
            cameraAngle = cameraAngle,
        )
    }
}

/**
 * MC 方块(按 [BlockState],含状态变体;可选带方块实体)。
 * 详见 [drawBlockState]。
 */
@Composable
fun MinecraftBlock(
    state: BlockState,
    modifier: Modifier = Modifier,
    size: DpSize = DpSize(48.dp, 48.dp),
    blockEntity: BlockEntity? = null,
    rotationX: Float = 30f,
    rotationY: Float = 225f,
    fill: Float = 0.625f,
    offsetY: Float = 0f,
) {
    Canvas(modifier.size(size)) {
        drawBlockState(
            state,
            this.size.width.coerceAtMost(this.size.height),
            blockEntity = blockEntity,
            rotationX = rotationX,
            rotationY = rotationY,
            fill = fill,
            offsetY = offsetY,
        )
    }
}