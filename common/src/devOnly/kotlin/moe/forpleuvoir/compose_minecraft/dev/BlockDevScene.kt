package moe.forpleuvoir.compose_minecraft.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import moe.forpleuvoir.compose_minecraft.platform.screen.ComposeScreen
import moe.forpleuvoir.compose_minecraft.platform.ui.draw.minecraftBlock
import moe.forpleuvoir.compose_minecraft.platform.ui.draw.minecraftItem
import moe.forpleuvoir.compose_minecraft.platform.ui.text.toTextStyle
import moe.forpleuvoir.compose_minecraft.platform.ui.text.withColor
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Style
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.entity.ChestBlockEntity
import net.minecraft.world.level.block.state.properties.Half
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * 方块渲染测试:`Modifier.minecraftBlock` —— 按 `BlockState` 离屏 PIP 渲染。
 *
 * 重点验证「物品形态拿不到、BlockState 形态拿得到」的东西:
 * 状态变体(楼梯朝向 / 上下半)、染色、自发光、cutout / translucent、方块实体内容。
 */
@Composable
fun BlockDevScene() {
    var rotationY by remember { mutableStateOf(225f) }
    var rotationX by remember { mutableStateOf(30f) }
    var tintRed by remember { mutableStateOf(false) }

    // 箱子:塞几组物品,验证方块实体内容能画出来(无 Level 时原版退化为单块箱)
    val chest = remember { ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState()) }

    // `Items.*` 的 holder components 由注册表**异步**重载绑定(DataComponentInitializers),
    // 主菜单刚打开时可能尚未 bind,直接 `ItemStack(Items.X)` 会抛
    // "Components not bound yet"(其它 dev scene 同样会踩)。这里轮询到成功为止。
    var itemsReady by remember { mutableStateOf(false) }
    var stairsStack by remember { mutableStateOf<ItemStack?>(null) }
    LaunchedEffect(Unit) {
        while (isActive && !itemsReady) {
            val result = runCatching {
                chest.setItem(0, ItemStack(Items.DIAMOND, 64))
                chest.setItem(1, ItemStack(Items.GOLD_INGOT, 64))
                chest.setItem(2, ItemStack(Items.EMERALD, 32))
                chest.setItem(9, ItemStack(Items.DIAMOND_SWORD))
                chest.setChanged()
                ItemStack(Items.OAK_STAIRS)
            }
            if (result.isSuccess) {
                stairsStack = result.getOrNull()
                itemsReady = true
            } else {
                delay(200)
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0x00121212))) {
        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
            BasicText(
                "方块渲染测试 (BlockState)",
                style = Style.EMPTY.withColor(Color.White).withBold(true).toTextStyle(),
            )
            Spacer(Modifier.height(8.dp))

            // ── 1. 基础方块 ──
            BlockSectionHeader("1. 基础方块 — 染色 / 自发光 / cutout·translucent")
            Spacer(Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BlockCell(Blocks.STONE, "石头", rotationX, rotationY, tintRed)
                BlockCell(Blocks.OAK_PLANKS, "橡木木板", rotationX, rotationY, tintRed)
                BlockCell(Blocks.DIAMOND_BLOCK, "钻石块", rotationX, rotationY, tintRed)
                BlockCell(Blocks.GRASS_BLOCK, "草方块(染色)", rotationX, rotationY, tintRed)
                BlockCell(Blocks.GLASS, "玻璃(translucent)", rotationX, rotationY, tintRed)
                BlockCell(Blocks.GLOWSTONE, "发光石(自发光)", rotationX, rotationY, tintRed)
                BlockCell(Blocks.OAK_LOG, "橡木原木", rotationX, rotationY, tintRed)
            }
            Spacer(Modifier.height(8.dp))

            // ── 2. 状态变体(核心对照)──
            BlockSectionHeader("2. 状态变体 — 物品形态拿不到,BlockState 拿得到")
            Spacer(Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                // 对照组:同一楼梯的物品形态 —— 只有一种朝向
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .size(72.dp)
                            .background(Color(0xFF263238))
                            .then(
                                stairsStack?.let { Modifier.minecraftItem(it) } ?: Modifier
                            )
                    )
                    Spacer(Modifier.height(2.dp))
                    BasicText(
                        if (stairsStack != null) "物品形态" else "物品形态(holder 未绑定)",
                        style = Style.EMPTY.withColor(Color(0xFFFFB74D)).toTextStyle(),
                    )
                }
                // StairBlock.FACING 只接受水平朝向(用 Direction.entries 会带上 UP/DOWN 抛异常)
                listOf(Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST).forEach { dir ->
                    val state = Blocks.OAK_STAIRS.defaultBlockState()
                        .setValue(StairBlock.FACING, dir)
                        .setValue(StairBlock.HALF, Half.BOTTOM)
                    BlockCell(state, dir.name, rotationX, rotationY, tintRed)
                }
                BlockCell(
                    Blocks.OAK_STAIRS.defaultBlockState()
                        .setValue(StairBlock.FACING, Direction.NORTH)
                        .setValue(StairBlock.HALF, Half.TOP),
                    "上半砖", rotationX, rotationY, tintRed,
                )
                BlockCell(
                    Blocks.OAK_STAIRS.defaultBlockState()
                        .setValue(StairBlock.FACING, Direction.EAST)
                        .setValue(StairBlock.WATERLOGGED, true),
                    "水logged", rotationX, rotationY, tintRed,
                )
            }
            Spacer(Modifier.height(8.dp))

            // ── 3. 其他带状态的方块 ──
            BlockSectionHeader("3. 其他状态方块 — 台阶 / 栅栏 / 门")
            Spacer(Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BlockCell(Blocks.OAK_SLAB, "台阶", rotationX, rotationY, tintRed)
                BlockCell(Blocks.OAK_FENCE, "栅栏", rotationX, rotationY, tintRed)
                BlockCell(Blocks.OAK_DOOR, "门", rotationX, rotationY, tintRed)
                BlockCell(Blocks.REDSTONE_LAMP, "红石灯", rotationX, rotationY, tintRed)
                BlockCell(Blocks.WATER, "水", rotationX, rotationY, tintRed)
                BlockCell(Blocks.LAVA, "岩浆", rotationX, rotationY, tintRed)
            }
            Spacer(Modifier.height(8.dp))

            // ── 4. 方块实体 ──
            BlockSectionHeader("4. 方块实体 — 箱子(内含钻石 / 金锭 / 绿宝石 / 钻石剑)")
            Spacer(Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .size(96.dp)
                            .background(Color(0xFF263238))
                            .minecraftBlock(
                                Blocks.CHEST.defaultBlockState(),
                                blockEntity = chest,
                                rotationX = rotationX,
                                rotationY = rotationY,
                            )
                    )
                    Spacer(Modifier.height(2.dp))
                    BasicText("箱子 + 内容物", style = Style.EMPTY.withColor(Color(0xFF90A4AE)).toTextStyle())
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .size(96.dp)
                            .background(Color(0xFF263238))
                            .minecraftBlock(
                                Blocks.CHEST.defaultBlockState()
                                    .setValue(ChestBlock.FACING, Direction.SOUTH),
                                blockEntity = chest,
                                rotationX = rotationX,
                                rotationY = rotationY,
                            )
                    )
                    Spacer(Modifier.height(2.dp))
                    BasicText("朝南", style = Style.EMPTY.withColor(Color(0xFF90A4AE)).toTextStyle())
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .size(96.dp)
                            .background(Color(0xFF263238))
                            .minecraftBlock(Blocks.CHEST.defaultBlockState(), rotationX = rotationX, rotationY = rotationY)
                    )
                    Spacer(Modifier.height(2.dp))
                    BasicText("仅方块模型", style = Style.EMPTY.withColor(Color(0xFF90A4AE)).toTextStyle())
                }
            }
            Spacer(Modifier.height(8.dp))

            // ── 5. 旋转 / 色调色控制 ──
            BlockSectionHeader("5. 旋转与色调色")
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                BlockButton("rotationY += 45°") { rotationY = (rotationY + 45f) % 360f }
                Spacer(Modifier.width(8.dp))
                BlockButton("rotationX += 15°") { rotationX = (rotationX + 15f) % 360f }
                Spacer(Modifier.width(8.dp))
                BlockButton("复位") { rotationX = 30f; rotationY = 225f }
                Spacer(Modifier.width(8.dp))
                BlockButton("色调色: ${if (tintRed) "红" else "白"}", if (tintRed) Color(0xFFB71C1C) else Color(0xFF37474F)) {
                    tintRed = !tintRed
                }
            }
            Spacer(Modifier.height(8.dp))

            // ── 6. alpha 透传 ──
            BlockSectionHeader("6. graphicsLayer alpha 透传")
            Spacer(Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(80.dp)
                        .graphicsLayer { alpha = 0.25f }
                        .background(Color(0xFF263238))
                        .minecraftBlock(Blocks.DIAMOND_BLOCK.defaultBlockState(), rotationX = rotationX, rotationY = rotationY)
                )
                Box(
                    Modifier
                        .size(80.dp)
                        .graphicsLayer { alpha = 0.6f }
                        .background(Color(0xFF263238))
                        .minecraftBlock(Blocks.DIAMOND_BLOCK.defaultBlockState(), rotationX = rotationX, rotationY = rotationY)
                )
                Box(
                    Modifier
                        .size(80.dp)
                        .background(Color(0xFF263238))
                        .minecraftBlock(Blocks.DIAMOND_BLOCK.defaultBlockState(), rotationX = rotationX, rotationY = rotationY)
                )
            }
            Spacer(Modifier.height(16.dp))

            // ── 返回 ──
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF37474F))
                    .clickable { if (!ComposeScreen.closeCurrent()) ComposeScreen.open { MinecraftDevSceneContent() } }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                BasicText("← 返回主菜单", style = Style.EMPTY.withColor(Color.White).toTextStyle())
            }
        }
    }
}

@Composable
private fun BlockCell(
    block: net.minecraft.world.level.block.Block,
    label: String,
    rotationX: Float,
    rotationY: Float,
    tintRed: Boolean,
) = BlockCell(block.defaultBlockState(), label, rotationX, rotationY, tintRed)

@Composable
private fun BlockCell(
    state: net.minecraft.world.level.block.state.BlockState,
    label: String,
    rotationX: Float,
    rotationY: Float,
    tintRed: Boolean,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(72.dp)
                .background(Color(0xFF263238))
                .minecraftBlock(
                    state,
                    color = if (tintRed) Color(0xFFFF0000) else Color.White,
                    rotationX = rotationX,
                    rotationY = rotationY,
                )
        )
        Spacer(Modifier.height(2.dp))
        BasicText(label, style = Style.EMPTY.withColor(Color(0xFF90A4AE)).toTextStyle())
    }
}

@Composable
private fun BlockSectionHeader(text: String) {
    BasicText(text, style = Style.EMPTY.withColor(Color(0xFF80CBC4)).withBold(true).toTextStyle())
}

@Composable
private fun BlockButton(text: String, background: Color = Color(0xFF37474F), onClick: () -> Unit) {
    Box(
        Modifier
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        BasicText(text, style = Style.EMPTY.withColor(Color.White).toTextStyle())
    }
}
