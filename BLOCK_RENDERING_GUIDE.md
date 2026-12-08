# 方块渲染使用指南（`BlockState` 级，含状态变体与方块实体）

> 对应平台版本 **`26.3-0.2.2`** 起。
> 读者对象:接入 Compose Minecraft Platform 的业务 Mod(及其编码 agent)。
> 本文只讲「怎样在 Compose UI 里画一个方块」,平台整体接入见 `PLATFORM_MIGRATION_GUIDE.md`。

---

## 1. 先搞清楚该用哪个 API

平台有两条「画一个立方体」的路,差别在于**吃的是什么数据**:

| 你想要的效果 | 用哪个 | 为什么 |
|---|---|---|
| 画一个**物品**(可能是方块形态) | `drawItemStack` / `MinecraftItem` / `Modifier.minecraftItem` | 走 `ItemStack` → item model |
| 画一个**方块的状态** | `drawBlockState` / `MinecraftBlock` / `Modifier.minecraftBlock` | 走 `BlockState` → `BlockModelResolver` |

关键区别:**物品形态下,方块的 `BlockState` 信息全部丢失**。`ItemStack(Items.OAK_STAIRS)`
拿不到它朝哪、是不是上半砖、有没有水logged,渲染出来永远是默认变体。
要表现「朝北的楼梯」「含水台阶」「双箱」这类东西,必须走方块通道。

反过来,如果只是要在背包格子里显示"某个物品",用物品通道更合适(它带附魔光效、
物品数量、耐久条那些物品语义)。

---

## 2. 前置条件

- 平台 Mod 版本 **≥ `26.3-0.2.2`**,Fabric / NeoForge 均可,行为一致;
- 依赖声明按 `PLATFORM_MIGRATION_GUIDE.md` 第 2 节写(`compose_minecraft` / `26.3-0.2.2`);
- 不需要任何额外依赖 —— 平台 JAR 已内嵌 Compose 运行时与方块渲染实现。

---

## 3. 三个入口(按使用场景选)

包路径统一在 `moe.forpleuvoir.compose_minecraft.platform.ui.draw`。

### 3.1 `DrawScope.drawBlockState` —— 在已有 Canvas / draw 块里画

```kotlin
fun DrawScope.drawBlockState(
    state: BlockState,
    size: Float = this.size.width.coerceAtMost(this.size.height),
    color: Color = Color.White,
    blockEntity: BlockEntity? = null,
    rotationX: Float = 30f,
    rotationY: Float = 225f,
    fill: Float = 0.625f,
    offsetY: Float = 0f,
)
```

```kotlin
Canvas(Modifier.size(64.dp)) {
    drawBlockState(Blocks.OAK_STAIRS.defaultBlockState())
}
```

### 3.2 `MinecraftBlock` —— Composable 便捷函数

```kotlin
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
)
```

```kotlin
MinecraftBlock(Blocks.FURNACE.defaultBlockState(), size = DpSize(64.dp, 64.dp))
```

> 注意:`MinecraftBlock` **没有** `color` 参数。需要染色时改用
> `Modifier.minecraftBlock(color = …)` 或 `drawBlockState(color = …)`。

### 3.3 `Modifier.minecraftBlock` —— 作为 Box/Column 的**背景层**

```kotlin
fun Modifier.minecraftBlock(
    state: BlockState,
    color: Color = Color.White,
    blockEntity: BlockEntity? = null,
    rotationX: Float = 30f,
    rotationY: Float = 225f,
    fill: Float = 0.625f,
    offsetY: Float = 0f,
): Modifier
```

```kotlin
Box(
    Modifier
        .size(96.dp)
        .background(Color(0xFF263238))
        .minecraftBlock(Blocks.CHEST.defaultBlockState(), blockEntity = chest)
) {
    BasicText("箱子")   // 文字画在方块之上
}
```

绘制顺序:`.background()` → `.minecraftBlock()` → 内容。所以它是**垫在内容下面**的,
适合做图标底板 / 卡片插画;要让方块盖住内容,用 `Canvas { drawBlockState(...) }` 自己控层。

---

## 4. 参数语义

| 参数 | 语义 | 注意 |
|---|---|---|
| `state` | 要画的 `BlockState` | 传**完整状态**,变体才会对。`Blocks.X.defaultBlockState()` 起步,再 `setValue(...)` |
| `size` / `size`(DpSize) | 渲染方块的目标方框(像素 / dp) | 内部按 `min(宽, 高)` 计算方块 1 格对应的像素数 |
| `fill` | 方块 1 格占 `min(宽,高)` 的比例 | 缺省 `0.625` = 原版物品栏 `display.gui` 的 scale。调大 = 方块占满,调小 = 留白更多 |
| `rotationX` | 绕 X 轴倾角(**度**) | 缺省 `30`:前倾,模拟俯视 |
| `rotationY` | 绕 Y 轴自转(**度**) | 缺省 `225`:露出三个面,物品栏经典视角 |
| `color` | 色调色(`Color`,乘算) | 缺省 `Color.White` = 不调制 |
| `offsetY` | 纵向位移(**方块单位**,1.0 = 一整格) | 让方块在方框内上下挪,比如让高模型不被裁 |
| `blockEntity` | 方块实体实例,见第 6 节 | null = 只画方块模型 |

旋转合成顺序:先绕 Y 自转,再绕 X 前倾(`Quaternionf().rotateX(rx).rotateY(ry)`)。
和 `drawEntity` 的参数语义一致,可以从实体那边直接搬数值。

---

## 5. 常见配方

### 5.1 带朝向的方块 / 状态变体

```kotlin
val stairs = Blocks.OAK_STAIRS.defaultBlockState()
    .setValue(StairBlock.FACING, Direction.NORTH)
    .setValue(StairBlock.HALF, Half.TOP)

MinecraftBlock(stairs)
```

`multipart` 方块(栅栏、铁栏杆、红石线)也直接生效 —— 连接状态由 `BlockState`
自身的属性决定,平台不做任何额外推导:

```kotlin
val fence = Blocks.OAK_FENCE.defaultBlockState()
    .setValue(FenceBlock.NORTH, true)
    .setValue(FenceBlock.EAST, true)
```

### 5.2 含水方块(waterlogged)

```kotlin
val wet = Blocks.OAK_STAIRS.defaultBlockState()
    .setValue(StairBlock.WATERLOGGED, true)
```

### 5.3 流体(水 / 岩浆)

**不需要特殊参数,直接传状态即可**,平台内部自动走 `FluidRenderer` 旁路:

```kotlin
MinecraftBlock(Blocks.WATER.defaultBlockState())
MinecraftBlock(Blocks.LAVA.defaultBlockState())
```

- 水的染色走原版平原水色(`0xFF3F76E4`),因为预览没有真实生物群系;
- 流体纹理是**多帧图集动画**,平台自动识别并逐帧重绘,不需要你做什么;
- 流体在预览里是**孤立一格**(四邻按空气处理),所以水面略低于顶点、走 still 材质
  而非 flowing —— 这是有意为之,便于看清方块本体。

### 5.4 自发光方块

```kotlin
MinecraftBlock(Blocks.GLOWSTONE.defaultBlockState())
```

预览不做世界光照,方块模型的 `lightEmission` 会自行抬升亮度;不需要额外开关。

### 5.5 染色

```kotlin
Modifier.minecraftBlock(Blocks.WHITE_WOOL.defaultBlockState(), color = Color(0xFFB71C1C))
```

### 5.6 调整视角

```kotlin
MinecraftBlock(
    Blocks.CRAFTING_TABLE.defaultBlockState(),
    rotationX = 15f,    // 少前倾一点,更接近正视
    rotationY = 45f,    // 只看一个角
    fill = 0.8f,        // 放大到 0.8
)
```

---

## 6. 带方块实体(箱子内容 / 告示牌文字 / 旗帜图案 / 头颅 / 床)

`blockEntity` 要传**真实实例**。渲染器会从实例上抽 `BlockEntityRenderState`,
再把内容画进同一个离屏纹理。

```kotlin
val chest = remember {
    ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState()).apply {
        setItem(0, ItemStack(Items.DIAMOND, 64))
        setItem(1, ItemStack(Items.GOLD_INGOT, 64))
        setChanged()
    }
}

MinecraftBlock(
    Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.SOUTH),
    blockEntity = chest,
)
```

要点:

- **实例必须在 `remember` 里保持稳定**。每次重组新建一个 `ChestBlockEntity`,
  平台会认为内容变了、重建离屏纹理,等于每帧重渲。
- 内容改了(比如 `setItem`)要调 `setChanged()`,并让持有它的状态变化触发重组。
- 有世界时可以直接用 `level.getBlockEntity(pos)` 拿到真实实例,双箱合并等
  世界相关逻辑会正常生效。
- **没有 Level 也能画**:平台会把 `mc.level` 挂到实例上;实在挂不上(比如主菜单
  阶段)就退化为 GUI 预览语义 —— 箱子画单块、朝向按 `BlockState`,不会崩。
- 个别方块实体渲染器若假定必须有 Level 而抛异常,平台会**吞掉并只画方块模型**,
  同时打印一次警告,不会炸屏。看到 `方块实体渲染状态抽取失败` 就说明踩到这类渲染器了。

---

## 7. 性能与缓存(重要)

平台为**每一组**(`state`, 尺寸, `rotationX`, `rotationY`, `fill`, `offsetY`, 方块实体实例)
维持一个离屏 PIP 渲染器 + 一张 GPU 纹理。

- **静态方块**(绝大多数):纹理跨帧复用,只在你改了参数时才重绘。放心用。
- **动画方块**(贴图是多帧图集动画的模型:流体、火焰、海晶灯闪烁、传送门等):
  每帧重绘,这是为了让纹理动画动起来,属于预期开销。
- **带方块实体**:每帧重绘(箱子开合、旗帜飘动这类动画不在方块模型里,没法静态化)。

实践建议:

- 一个滚动列表里塞几百个**不同的**方块状态会撑爆纹理数(每格一张)。列表项请
  **复用有限的几个状态**,或者在滚出视口后不要再触发绘制;
- 同一个 `state` + 同一组参数的多个格子**共享**同一个渲染器,不额外占纹理,可以放心重复;
- 不要在 `onDraw` / `draw` 阶段做 `BlockState` 的昂贵构造,状态本身是 interned 单例,
  `setValue` 返回缓存实例,开销很低 —— 但仍建议在 `remember` 里算好后复用。

---

## 8. 底层通道(需要自己拼 `BlockRenderState` 时)

上面三个入口最终都会走渲染插件 `McBlockPlugin`(`TAG = Identifier("compose_minecraft", "block")`)。
如果你有自己的管道、需要直接提交状态,可以绕过插件:

```kotlin
import androidx.compose.ui.unit.IntSize
import moe.forpleuvoir.compose_minecraft.platform.render.state.BlockRenderState
import moe.forpleuvoir.compose_minecraft.platform.render.toMatrix3x2f
import moe.forpleuvoir.compose_minecraft.platform.render.toScreenRectangle
import net.minecraft.client.renderer.block.BlockModelRenderState
import net.minecraft.client.renderer.block.BlockModelResolver
import net.minecraft.client.renderer.block.model.BlockDisplayContext
import org.joml.Quaternionf

val modelState = BlockModelRenderState().also {
    BlockModelResolver(mc.modelManager).update(it, blockState, BlockDisplayContext.create())
}

// context 为 CustomDrawContext,拿到当前 sink / 矩阵 / scissor
context.sink.addBlock(
    BlockRenderState(
        pose = context.matrix.toMatrix3x2f(),
        blockModelRenderState = modelState,
        blockEntityRenderState = null,
        x = 0, y = 0,
        size = IntSize(64, 64),
        color = -1,
        scissorArea = context.scissor?.toScreenRectangle(),
        rotation = Quaternionf().rotateX(Math.toRadians(30.0).toFloat()).rotateY(Math.toRadians(225.0).toFloat()),
        scale = 64 * 0.625f,
        blockState = blockState,   // 流体必需,不给就不画水/岩浆
        animated = false,          // 模型含动画纹理时置 true,否则纹理会被跨帧复用
    )
)
```

`BlockRenderState` 里两个容易踩的字段:

- `blockState`:流体方块**必须**给。`BlockModelResolver` 走的 `BlockModelSet` 不含流体,
  内部另走 `FluidRenderer` 旁路;不给这个字段水/岩浆就什么都不画。
- `animated`:标错不会崩,但动画会停在第一帧。自己判定的话,口径只有一个 ——
  问贴图「是不是多帧动画」:
  模型 → 遍历 `blockStateModelSet.get(state).collectParts(...)` 拿到的每个 quad,
  `materialInfo().sprite().isAnimated()` 任一为真;
  流体 → `fluidStateModelSet.get(state.fluidState)` 的三个材质 sprite 的 `isAnimated()`。

---

## 9. 绝对不要做的事

- **不要**为了画方块去引 Skia / Skiko,平台不支持也不需要;
- **不要**自己 `submit` 到 `GuiRenderState` 节点树 —— 平台的渲染是独立工作流
  (`ComposeGuiRenderer` 经帧钩子提交),绕过去会和 Compose 图层顺序打架;
- **不要**在 ItemStack 上想办法恢复状态变体 —— 那条路的信息在建 item model 时就丢了;
- **不要**每帧新建 `BlockEntity` 实例(见第 6 节);
- **不要**指望 `MinecraftBlock` 接受 `color`,它没有该参数,要染色走 Modifier 版。

---

## 10. 与上一版本(0.2.1)的差异

- 新增方块渲染通道:`drawBlockState` / `MinecraftBlock` / `Modifier.minecraftBlock`
  / `GuiCommandSink.addBlock` / `BlockRenderState` / `McBlockPlugin`;
- 方块状态变体(朝向 / 半砖 / 水logged / multipart)、染色、自发光、cutout·translucent
  全部按 `BlockState` 生效;
- 支持方块实体内容叠加;
- 支持流体(水 / 岩浆 / 模组自定义流体)与动画纹理;
- 旧的物品 / 实体 / 纹理 / 文本通道**行为不变**,无破坏性改动 —— 升级只需换 JAR 与版本声明。
