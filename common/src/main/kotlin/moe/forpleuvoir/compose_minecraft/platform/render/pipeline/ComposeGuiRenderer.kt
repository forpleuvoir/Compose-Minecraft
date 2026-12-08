package moe.forpleuvoir.compose_minecraft.platform.render.pipeline
import moe.forpleuvoir.compose_minecraft.mc

import com.mojang.blaze3d.ProjectionType
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexConsumer
import moe.forpleuvoir.compose_minecraft.platform.render.text.FontResolver
import moe.forpleuvoir.compose_minecraft.platform.render.text.GlyphAtlas
import moe.forpleuvoir.compose_minecraft.platform.render.text.GlyphCache
import moe.forpleuvoir.compose_minecraft.platform.render.text.GuiGlyphRenderState
import moe.forpleuvoir.compose_minecraft.platform.render.text.MinecraftGuiText
import moe.forpleuvoir.compose_minecraft.platform.ui.text.MinecraftCustomFonts
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.font.TextRenderable
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.renderer.Projection
import net.minecraft.client.renderer.ProjectionMatrixBuffer
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.StagedVertexBuffer
import net.minecraft.client.renderer.state.WindowRenderState
import net.minecraft.client.renderer.state.gui.GlyphRenderState
import net.minecraft.client.renderer.state.gui.GuiElementRenderState
import net.minecraft.client.renderer.state.gui.GuiItemRenderState
import net.minecraft.client.renderer.state.gui.GuiTextRenderState
import net.minecraft.client.renderer.state.gui.pip.OversizedItemRenderState
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState
import org.joml.Matrix3x2f
import org.joml.Matrix4f
import org.joml.Vector2f
import moe.forpleuvoir.compose_minecraft.platform.render.state.ItemRenderState
import moe.forpleuvoir.compose_minecraft.platform.render.state.BlockRenderState
import moe.forpleuvoir.compose_minecraft.platform.render.pip.EntityPipRenderState
import moe.forpleuvoir.compose_minecraft.platform.render.pip.ComposeOversizedItemRenderer
import moe.forpleuvoir.compose_minecraft.platform.render.pip.ComposeBlockRenderer
import moe.forpleuvoir.compose_minecraft.platform.render.pip.ComposeOversizedEntityRenderer
import java.util.*
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import moe.forpleuvoir.compose_minecraft.mixin.GuiRendererMixin
import moe.forpleuvoir.compose_minecraft.platform.screen.ComposeScreen
import moe.forpleuvoir.compose_minecraft.platform.screen.MinecraftComposeScene
import net.minecraft.client.gui.render.GuiItemAtlas
import net.minecraft.client.gui.render.GuiRenderer
import net.minecraft.client.renderer.state.gui.GuiRenderState
import net.minecraft.client.renderer.state.gui.pip.GuiEntityRenderState


/**
 * Compose 命令收集器:渲染上下文只向 sink 追加渲染状态,不接触 MC 的 [net.minecraft.client.renderer.state.gui.GuiRenderState]。
 *
 * 由 [MinecraftRenderContext] 在 extract 阶段填充(每帧),[ComposeGuiRenderer.render] 在 gui 阶段提交。
 */
interface GuiCommandSink {
    fun addElement(element: GuiElementRenderState)

    fun addText(text: GuiTextRenderState)

    /**
     * 追加一个物品渲染状态:与 [GuiRenderState.addItem] 对齐 ——
     * 由渲染器在 prepare 阶段统一经 [GuiItemAtlas] 烘焙后转为 blit 提交。
     * 默认空实现(不支持物品的 sink 忽略)。
     */
    fun addItem(item: ItemRenderState) = Unit

    /**
     * 追加一个实体渲染状态:包装原版 [GuiEntityRenderState] + 色调色,
     * 由渲染器在 prepare 阶段经 [ComposeOversizedEntityRenderer] 离屏 PIP 渲染。
     * 默认空实现(不支持实体的 sink 忽略)。
     */
    fun addEntity(entity: EntityPipRenderState) = Unit

    /**
     * 追加一个方块渲染状态:携带 `BlockState` 解析出的方块模型(+ 可选方块实体),
     * 由渲染器在 prepare 阶段经 [moe.forpleuvoir.compose_minecraft.platform.render.pip.ComposeBlockRenderer]
     * 离屏 PIP 渲染。默认空实现(不支持方块的 sink 忽略)。
     */
    fun addBlock(block: BlockRenderState) = Unit

    /**
     * 追加一个画中画渲染状态(原版 [GuiRenderState.addPicturesInPictureState]):
     * 实体预览(GuiEntityRenderState)、oversized 物品等 PIP 内容。
     * 默认空实现(不支持 PIP 的 sink 忽略)。
     */
    fun addPicturesInPictureState(state: PictureInPictureRenderState) = Unit

    /**
     * 追加一个来自原版通道(GUI 单位坐标)的元素,按 [scale](= guiScale)换算进
     * 1:1 像素空间:顶点在 buildVertices 出口统一缩放(元素原样转发,自定义
     * [GuiElementRenderState] 子类同样生效),scissor/bounds 同步换算。
     * 默认退化为不缩放提交(不支持缩放的 sink 保底可见)。
     */
    fun addScaledElement(element: GuiElementRenderState, scale: Float) = addElement(element)

    /**
     * 追加一个来自原版通道(GUI 单位坐标)的文本,按 [scale](= guiScale)换算进
     * 1:1 像素空间(pose 左乘缩放矩阵,scissor 同步换算)。
     * 默认退化为不缩放提交(不支持缩放的 sink 保底可见)。
     */
    fun addScaledText(text: GuiTextRenderState, scale: Float) = addText(text)
}

/**
 * 独立的 Compose GUI 渲染器:与 MC 原版 [GuiRenderer] 平级,
 * 但拥有完全独立的上下文,解决原版 GUI 渲染链路的两个精度问题:
 *
 * 1. **裁剪精度丢失**:原版 [GuiRenderer] 的 enableScissor 把
 *    GUI 单位 scissor × guiScale 后 `(int)` 截断 —— 裁剪边界并非实际像素;
 * 2. **非像素投影**:原版投影 = `窗口 / guiScale`(GUI 单位),场景坐标是缩放后的值。
 *
 * 本渲染器:
 * - 投影 = `setupOrtho(1000, 11000, window.width, window.height, true)` —— **1:1 像素**,
 *   场景尺寸 = 窗口像素,1dp == 1px;
 * - scissor 像素级直接提交(不乘 guiScale、不截断),钳制到窗口避免 RenderPass 越界 IAE;
 * - 排序自管:阴影命令最先(最底),其余保持 Compose 记录顺序(z 序),不再需要
 *   原 GuiRenderStateMixin 的排序 hack(该 mixin 已随独立工作流删除);
 * - 文本复用原版字体渲染:GuiTextRenderState.ensurePrepared() → GlyphRenderState;
 * - 与原版共存:Compose 屏打开时本渲染器先提交 Compose 内容(Compose 先画),
 *   原版 guiRenderer 随后绘制 —— F3 调试覆盖层(debug overlay)是原版
 *   Gui.extractRenderState 中独立调用,以最后一个 stratum 画在 Compose 之上
 *   (FPS 信息最上可见);原版 HUD/toast 提取逻辑完全不变。
 *
 * 挂载:extract 阶段由 [MinecraftComposeScene.renderFrame] 填充本收集器;
 * gui 阶段由 [moe.forpleuvoir.compose_minecraft.mixin.GuiRendererMixin] 在
 * 原版 GuiRenderer.render 的 draw() 调用**之前**调用 [render](Compose 先画,
 * 原版随后绘制,F3 调试覆盖层盖在 Compose 之上;不依赖原版 draws 状态,
 * 注入点必触发)。
 */
class ComposeGuiRenderer : GuiCommandSink {


    /**
     * 本帧收集的 GUI 命令(**按记录顺序交错**)—— 保持 Compose z 序:
     * 元素/文本/物品/画中画全部交错记录,prepare 时按记录顺序逐条处理,
     * 不做任何分列批量渲染(否则会穿透上方元素,如 Dialog scrim)。
     */
    private val items = ArrayList<Item>()

    /** 单个有序命令:元素/文本/物品/实体画中画/方块/画中画六选一;[scale] = 原版通道坐标换算(1f = 已像素空间) */
    private class Item(
        val element: GuiElementRenderState? = null,
        val text: GuiTextRenderState? = null,
        val itemState: ItemRenderState? = null,
        val entityState: EntityPipRenderState? = null,
        val blockState: BlockRenderState? = null,
        val pipState: PictureInPictureRenderState? = null,
        val scale: Float = 1f,
    )

    /**
     * 吸收另一收集器的命令到**本收集器末尾**(元素顺序在自身之前,用于
     * 「渲染父屏」:父屏内容画在子屏之下),并清空对方 —— 对方收集器不被提交
     * (父屏已 removed,renderer 未注册),每帧被重新填充,不清空会无限累积。
     *
     * 吸收前先落盘双方开启中的文本批次 —— 父屏批次必须先于本屏既有
     * 元素之后、被吸收内容之前定序,否则跨渲染器的连续同 key run 会错序。
     */
    fun absorbAndClear(other: ComposeGuiRenderer) {
        flushTextBatch()
        other.flushTextBatch()
        items.addAll(other.items)
        other.items.clear()
    }

    /** 分组后的 draw 列表(同 pipeline/scissor/texture 合并) */
    private val draws = ArrayList<Draw>()

    /** 顶点缓冲(与原版 GuiRenderer 同构:staging → GPU 池,容量 786432 字节) */
    private val vertexBuffer = StagedVertexBuffer({ "Compose GUI Vertex Buffer" }, 786432)

    private val guiProjection = Projection()

    private val guiProjectionMatrixBuffer = ProjectionMatrixBuffer("compose-gui")

    private var previousScissorArea: ScreenRectangle? = null
    private var previousPipeline: RenderPipeline? = null
    private var previousTextureSetup: TextureSetup? = null
    private var previousDraw: StagedVertexBuffer.Draw? = null

    /**
     * 物品离屏(PIP)渲染器缓存:按稳定 key([ItemRenderState.identityKey],如 Item 单例)各持独立纹理,
     * 同一物品跨帧复用。
     *
     * **不做按数量淘汰** —— 与 [net.minecraft.client.gui.render.GuiRenderer] 一致:
     * 帧末只关「本帧没被用到」的渲染器([clearUnusedPipRenderers])。按数量 LRU 时,
     * 一屏可见物品数就可能超过上限,于是每帧都在淘汰 + 重新离屏渲染(卡),
     * 而且淘汰发生在 prepare 期间 —— 会释放本帧 blit 命令仍在引用的纹理(崩)。
     */
    private val itemPipRenderers = LinkedHashMap<Any, ComposeOversizedItemRenderer>()

    /**
     * 实体离屏(PIP)渲染器缓存:按稳定 key([EntityPipRenderState.identityKey],如实体实例标识)
     * 各持独立纹理,同一实体跨帧复用;淘汰策略同物品(帧末清理本帧未使用)。
     */
    private val entityPipRenderers = LinkedHashMap<Any, ComposeOversizedEntityRenderer>()

    /**
     * 方块离屏(PIP)渲染器缓存:按 [BlockRenderState.identityKey]
     * ([moe.forpleuvoir.compose_minecraft.platform.render.state.BlockPipKey]:
     * 方块状态 + 尺寸 + 旋转 + fill + 位移 + 方块实体实例标识)各持独立纹理;
     * 淘汰策略同物品(帧末清理本帧未使用)。
     */
    private val blockPipRenderers = LinkedHashMap<Any, ComposeBlockRenderer>()

    /**
     * 原版 [net.minecraft.client.gui.render.GuiRenderer.clearUnusedOversizedItemRenderers]:
     * 帧末关闭本帧没被用到的 PIP 渲染器并释放其纹理,用过的清标志留给下一帧。
     * 调用点在 draw/submit 之后,此时本帧命令已提交,释放纹理安全。
     */
    private fun clearUnusedPipRenderers() {
        if (itemPipRenderers.isNotEmpty()) {
            val iterator = itemPipRenderers.entries.iterator()
            while (iterator.hasNext()) {
                val renderer = iterator.next().value
                if (renderer.usedOnThisFrame) renderer.resetUsedOnThisFrame()
                else {
                    renderer.close()
                    iterator.remove()
                }
            }
        }
        if (entityPipRenderers.isNotEmpty()) {
            val iterator = entityPipRenderers.entries.iterator()
            while (iterator.hasNext()) {
                val renderer = iterator.next().value
                if (renderer.usedOnThisFrame) renderer.resetUsedOnThisFrame()
                else {
                    renderer.close()
                    iterator.remove()
                }
            }
        }
        if (blockPipRenderers.isNotEmpty()) {
            val iterator = blockPipRenderers.entries.iterator()
            while (iterator.hasNext()) {
                val renderer = iterator.next().value
                if (renderer.usedOnThisFrame) renderer.resetUsedOnThisFrame()
                else {
                    renderer.close()
                    iterator.remove()
                }
            }
        }
    }
    
    // ──  文本批次合并状态 ─────────────────────────────────────────────
    //
    // 目标:同页同 scissor 的**连续** gui_text run 合并为单次提交,消掉每 run 的
    // 元素对象/数组拷贝/bounds 计算等固定开销。层级安全设计(Compose UI 树的
    // z 序 = 记录顺序,**绝不做原版 sortElements 式重排**):
    // - 合并仅发生在记录顺序中相邻的 run 之间 —— flush-on-key-change:
    //   (page, scissor) 变化、或任何非文本元素插入,立即落盘再开新批;
    // - 落盘元素按开启批时序 append 进 [items],所有 quad 的绘制顺序与逐元素
    //   提交完全一致,SrcOver 混合结果不变 → 层级零变化;
    // - 缓冲为原始数组 + 游标,容量跨帧复用(稳态零分配)。

    /** 是否有开启中的文本批 */
    private var textBatchOpen = false

    /** 开启批的图集页(纹理绑定 key) */
    private var textBatchPage = -1

    /** 开启批的 scissor(裁剪 key;ScreenRectangle 值相等语义) */
    private var textBatchScissor: ScreenRectangle? = null

    /** 交错 [x, y, u, v] 平铺缓冲(**世界坐标**,追加时已按各自 pose 预变换) */
    private var textBatchVertices = FloatArray(2048)

    /** 每顶点 0xAARRGGBB 缓冲 */
    private var textBatchColors = IntArray(512)

    private var textBatchVCount = 0
    private var textBatchCCount = 0

    /** pose 预变换 scratch(渲染线程单线程复用;与原版 addVertexWith2DPose 同一实现) */
    private val transformVec2 = Vector2f()

    // ── GuiCommandSink ─────────────────────────────────────────

    override fun addElement(element: GuiElementRenderState) {
        if (element is GuiGlyphRenderState) {
            val scissor = element.scissorArea()
            if (!textBatchOpen ||
                element.pageIndex != textBatchPage ||
                scissorChanged(scissor, textBatchScissor)
            ) {
                flushTextBatch()
                textBatchOpen = true
                textBatchPage = element.pageIndex
                textBatchScissor = scissor
            }
            appendTextElement(element)
            return
        }
        // 非文本元素是天然的批次屏障:先落盘,保住其前后内容的相对顺序
        flushTextBatch()
        items.add(Item(element = element))
    }

    override fun addText(text: GuiTextRenderState) {
        flushTextBatch()
        items.add(Item(text = text))
    }

    override fun addItem(item: ItemRenderState) {
        flushTextBatch()
        items.add(Item(itemState = item))
    }

    override fun addEntity(entity: EntityPipRenderState) {
        flushTextBatch()
        items.add(Item(entityState = entity))
    }

    override fun addBlock(block: BlockRenderState) {
        flushTextBatch()
        items.add(Item(blockState = block))
    }

    override fun addPicturesInPictureState(state: PictureInPictureRenderState) {
        flushTextBatch()
        items.add(Item(pipState = state))
    }

    override fun addScaledElement(element: GuiElementRenderState, scale: Float) {
        flushTextBatch()
        items.add(Item(element = element, scale = scale))
    }

    override fun addScaledText(text: GuiTextRenderState, scale: Float) {
        flushTextBatch()
        items.add(Item(text = text, scale = scale))
    }

    /**
     * 追加一个 [GuiGlyphRenderState] 的 quad 到开启批:局部坐标经该元素自带
     * pose 预变换为世界坐标(与原版 `addVertexWith2DPose` 内部同为
     * `Matrix3x2fc.transformPosition`,恒等替换),UV/顶点色原样拷贝。
     */
    private fun appendTextElement(element: GuiGlyphRenderState) {
        val src = element.vertices
        val srcColors = element.colors
        val needV = textBatchVCount + src.size
        val needC = textBatchCCount + srcColors.size
        if (textBatchVertices.size < needV) {
            textBatchVertices = textBatchVertices.copyOf(maxOf(needV, textBatchVertices.size * 2))
        }
        if (textBatchColors.size < needC) {
            textBatchColors = textBatchColors.copyOf(maxOf(needC, textBatchColors.size * 2))
        }
        val pose = element.pose
        var si = 0 // 源顶点游标(x,y,u,v)
        var vi = 0 // 源顶点序号(取色)
        var di = textBatchVCount
        var ci = textBatchCCount
        while (si + 4 <= src.size) {
            pose.transformPosition(src[si], src[si + 1], transformVec2)
            textBatchVertices[di] = transformVec2.x
            textBatchVertices[di + 1] = transformVec2.y
            textBatchVertices[di + 2] = src[si + 2]
            textBatchVertices[di + 3] = src[si + 3]
            textBatchColors[ci] = srcColors[vi]
            vi++
            di += 4
            ci++
            si += 4
        }
        textBatchVCount = needV
        textBatchCCount = needC
    }

    /**
     * 落盘开启中的文本批:整段拷贝为精确长度数组,作为单个合并元素按当前
     * 记录位置 append 进 [items]。key 复位,缓冲容量保留跨帧复用。
     */
    private fun flushTextBatch() {
        if (!textBatchOpen) return
        val page = textBatchPage
        val scissor = textBatchScissor
        textBatchOpen = false
        textBatchPage = -1
        textBatchScissor = null
        if (textBatchVCount == 0) return
        items.add(
            Item(
                element = MergedTextRenderState(
                    vertices = textBatchVertices.copyOf(textBatchVCount),
                    colors = textBatchColors.copyOf(textBatchCCount),
                    scissor = scissor,
                    pageIndex = page,
                ),
            )
        )
        textBatchVCount = 0
        textBatchCCount = 0
    }

    // ── 提交(仿原版 GuiRenderer.render:prepare → upload → draw)────

    /**
     * GUI 提交阶段失败回调(崩溃恢复)。
     *
     * [render] 运行在原版 GUI 绘制流程内:此时既不能切屏也不能推进关闭流程,故只把异常
     * 上报给宿主(见 [ComposeScreen] 的崩溃收口),由它在**下一帧帧提取**时按崩溃流程
     * 关屏;本帧已收集的命令被丢弃,不会把半成品提交到 GPU。
     *
     * 为空时异常照旧向上抛出(交给原版崩溃报告,与未接入崩溃恢复的场景一致)。
     */
    var onRenderFailure: ((Throwable) -> Unit)? = null

    /**
     * 本帧背景模糊半径(采样像素数):null = 不模糊。
     *
     * extract 阶段由 [ComposeScreen.extractBackground] 按屏策略写入,gui 阶段读取:
     * - [moe.forpleuvoir.compose_minecraft.mixin.GuiRendererMixin]:非 null 时在提交
     *   Compose 内容**之前**执行 blur 后处理(原版 GUI 无 after-blur 段 draw 时补做一次),
     *   因此已画入主渲染目标的内容(世界 / 原版父屏 / 原版 GUI)被模糊,Compose 内容保持锐利;
     * - [moe.forpleuvoir.compose_minecraft.mixin.GameRendererMixin]:非 null 时替换本帧
     *   Globals UBO 的 `MenuBlurRadius`(box_blur 后处理的模糊半径)。
     */
    @JvmField
    var backgroundBlurRadius: Int? = null

    /**
     * 提交当前帧收集的 Compose 内容。由 [GuiRendererMixin] 在 gui 阶段、
     * 原版 GuiRenderer.render 的 draw() 调用**之前**调用
     * (Compose 先画,原版随后绘制,F3 调试覆盖层盖在 Compose 之上;
     * 注入点不依赖原版 draws 状态)。
     *
     * 抛出时:丢弃本帧残料 → 交给 [onRenderFailure];无宿主时原样抛出。
     */
    fun render() {
        try {
            submit()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            discardFrame()
            onRenderFailure?.invoke(t) ?: throw t
        }
    }

    /** 丢弃本帧已收集/已分组的命令(提交半途失败时用,避免残料进入下一帧)。 */
    private fun discardFrame() {
        items.clear()
        draws.clear()
        textBatchOpen = false
        textBatchPage = -1
        textBatchScissor = null
        textBatchVCount = 0
        textBatchCCount = 0
    }

    /** 提交主体:收集批次落盘 → prepare → upload → draw → 帧末清理。 */
    private fun submit() {
        // 自定义字体自愈 —— 资源重载清空 FontManager.fontSets 后重建已注册字体
        // (无注册时 O(1) 空检查,见 MinecraftCustomFonts.ensureAlive)
        MinecraftCustomFonts.ensureAlive()
        // 字体管线代次刷新:FontSet 换代(异步装载完成 / 资源重载)会让度量池里的 advance 过期,
        // 换代即清池并让已排版文本重算,避免布局宽度停留在回退字形上
        FontResolver.refreshFontState()
        //  图集 LRU 时钟 + 活跃页水位淘汰(淘汰页本帧不再分配,
        // 游标在帧末 flushRetiredPages 重置复用)
        GlyphCache.onFrameStart()
        // 收集阶段(extract)开启的文本批在本帧 prepare 前落盘
        flushTextBatch()
        if (items.isEmpty()) {
            GlyphAtlas.flushRetiredPages()
            clearUnusedPipRenderers()
            return
        }
        prepare()
        vertexBuffer.upload()
        draw()
        // 帧末清理(对应原版 GuiRenderer.render 的 endDraw/endFrame/clear 段)
        vertexBuffer.endDraw()
        vertexBuffer.endFrame()
        draws.clear()
        items.clear()
        // draw 完成后重置已退役页游标 —— 此前本帧元素仍持有旧槽位 UV,
        // 提前重置会让下一帧收集阶段覆盖其内容造成花屏
        GlyphAtlas.flushRetiredPages()
        clearUnusedPipRenderers()
    }

    /**
     * 准备阶段:按**记录顺序**逐条处理本帧命令:
     * - 元素 → 直接追加到 mesh(按 pipeline/scissor/textureSetup 分组);
     * - 文本 → [GuiTextRenderState] 立即 [GlyphRenderState] 化(复用原版字体渲染)
     *   并就地追加到 mesh;
     * - 物品 → 离屏 PIP 渲染(按 [ItemRenderState.size])→ blit 追加到 mesh;
     * - 画中画 → 待接入专用 renderer。
     *
     * **不做任何重排**:记录顺序即 Compose z 序。物品/画中画必须与元素/文本交错,
     * 否则会穿透上方元素(如 Popup 盖不住物品)。
     */
    private fun prepare() {
        previousScissorArea = null
        previousPipeline = null
        previousTextureSetup = null
        previousDraw = null
        for (item in items) {
            when {
                item.element != null -> addElementToMesh(
                    if (item.scale != 1f) ScaledElementRenderState(item.element, item.scale)
                    else item.element
                )
                item.text != null -> {
                    val text = item.text
                    val s = item.scale
                    val pose =
                        if (s != 1f) Matrix3x2f().scaling(s, s).mul(text.pose)
                        else text.pose
                    val scissor = if (s != 1f) text.scissor?.scaled(s) else text.scissor
                    text.ensurePrepared().visit(object : Font.GlyphVisitor {
                        override fun acceptRenderable(renderable: TextRenderable) {
                            addElementToMesh(GlyphRenderState(pose, renderable, scissor))
                        }
                    })
                }
                item.itemState != null -> prepareItem(item.itemState, mc)
                item.entityState != null -> prepareEntity(item.entityState, mc)
                item.blockState != null -> prepareBlock(item.blockState, mc)
                item.pipState != null -> { /* 其他 PIP 类型暂不处理 */ }
            }
        }
    }

    /**
     * 物品渲染:所有物品走离屏 PIP([ComposeOversizedItemRenderer] 原 OversizedItemRenderer 机制),
     * 每个物品按 [ItemRenderState.size] 渲染到独立纹理再 blit —— 内容分辨率 = 目标尺寸,
     * 不写死 16×16,支持任意 size/动画。画在 Compose 内容之上(原版 item 同批次语义)。
     */

    /** 单物品离屏渲染:每个模型身份一个独立 renderer/纹理(防止同帧互相覆盖)。 */
    private fun prepareItem(entry: ItemRenderState, mc: Minecraft) {
        // 缓存键 = identityKey(缺省回退 modelIdentity:模型链 + foil + tint + select 分支
        // 的 List,内容相等即命中)+ 尺寸 —— 同类型不同组件(附魔/自定义模型/染色)
        // 各自持有纹理互不覆盖;同一物品在不同尺寸(网格 42dp / 容器 32dp 等)
        // 不会来回 resize 同一张纹理。
        val key = (entry.identityKey ?: entry.itemStackRenderState.modelIdentity) to entry.size
        val renderer = itemPipRenderers.getOrPut(key) {
            ComposeOversizedItemRenderer { addElementToMesh(it) }
        }
        renderer.markUsedOnThisFrame()
        renderer.prepare(
            OversizedItemRenderState(
                GuiItemRenderState(
                    entry.pose,
                    entry.itemStackRenderState,
                    entry.x,
                    entry.y,
                    entry.scissorArea,
                ),
                entry.x,
                entry.y,
                entry.x + entry.size.width,
                entry.y + entry.size.height,
            ),
            mc.gameRenderer.featureRenderDispatcher(),
            1,
            entry.color,
        )
    }

    /**
     * 实体离屏渲染:每个实体实例(identityKey)一个独立 renderer/纹理
     * (防止同帧多个实体实例互相覆盖纹理),色调色经 [EntityPipRenderState.color] 传入。
     */
    private fun prepareEntity(entry: EntityPipRenderState, mc: Minecraft) {
        val renderer = entityPipRenderers.getOrPut(entry.identityKey) {
            ComposeOversizedEntityRenderer { addElementToMesh(it) }
        }
        renderer.markUsedOnThisFrame()
        renderer.prepare(entry.state, mc.gameRenderer.featureRenderDispatcher(), 1, entry.color, entry.pose)
    }

    /**
     * 方块离屏渲染:每个 [BlockRenderState.identityKey](方块状态 + 尺寸 + 旋转 + fill +
     * 位移 + 方块实体实例标识)一个独立 renderer/纹理,防止同帧多个方块互相覆盖纹理。
     *
     * identityKey 缺省(外部直接构造 [BlockRenderState] 且未给 key)时退化为
     * 「尺寸 + 旋转 + scale + 位移」粗粒度 key —— 此时 `textureIsReadyToBlit` 恒 false
     * (key 为 null 不复用),只是同槽位每帧重绘,不会画错。
     */
    private fun prepareBlock(entry: BlockRenderState, mc: Minecraft) {
        val key: Any = entry.identityKey ?: BlockPipFallbackKey(entry.size, entry.rotation, entry.scale, entry.offsetY)
        val renderer = blockPipRenderers.getOrPut(key) {
            ComposeBlockRenderer { addElementToMesh(it) }
        }
        renderer.markUsedOnThisFrame()
        renderer.prepare(entry, mc.gameRenderer.featureRenderDispatcher(), 1, entry.color, entry.pose)
    }

    /** [BlockRenderState.identityKey] 缺省时的粗粒度缓存 key(不含方块状态,见 [prepareBlock])。 */
    private data class BlockPipFallbackKey(
        val size: androidx.compose.ui.unit.IntSize,
        val rotation: org.joml.Quaternionf,
        val scale: Float,
        val offsetY: Float,
    )

    private fun addElementToMesh(elementState: GuiElementRenderState) {
        val pipeline = elementState.pipeline()
        val textureSetup = elementState.textureSetup()
        val scissorArea = elementState.scissorArea()
        if (previousDraw == null
            || pipeline !== previousPipeline
            || scissorChanged(scissorArea, previousScissorArea)
            || textureSetup != previousTextureSetup
        ) {
            previousPipeline = pipeline
            previousTextureSetup = textureSetup
            previousScissorArea = scissorArea
            previousDraw = vertexBuffer.appendDraw(
                pipeline.getVertexFormatBinding(0)!!,
                pipeline.primitiveTopology,
            )
            draws.add(Draw(previousDraw!!, pipeline, textureSetup, scissorArea))
        }
        elementState.buildVertices(vertexBuffer.getVertexBuilder(previousDraw!!))
    }

    private fun scissorChanged(newScissor: ScreenRectangle?, oldScissor: ScreenRectangle?): Boolean =
        newScissor != oldScissor

    /**
     * 原版通道元素的缩放包装(「整批附加 guiScale 矩阵」机制):
     * 元素**原样**持有(模组自定义 [GuiElementRenderState] 子类同样生效),
     * 顶点在 buildVertices 出口经 [ScaledVertexConsumer] 统一缩放
     * (GUI 单位 → 1:1 像素),scissor/bounds 同步换算。
     */
    private class ScaledElementRenderState(
        private val delegate: GuiElementRenderState,
        private val scale: Float,
    ) : GuiElementRenderState {
        override fun pipeline(): RenderPipeline = delegate.pipeline()
        override fun textureSetup(): TextureSetup = delegate.textureSetup()
        override fun scissorArea(): ScreenRectangle? = delegate.scissorArea()?.scaled(scale)
        override fun bounds(): ScreenRectangle? = delegate.bounds()?.scaled(scale)
        override fun buildVertices(vertexConsumer: VertexConsumer) =
            delegate.buildVertices(ScaledVertexConsumer(vertexConsumer, scale))
    }

    /**
     * 缩放顶点消费者:所有 pose 应用(addVertexWith2DPose 等默认方法)最终都
     * 汇聚到 addVertex(float,float,float),在此对 x/y 统一乘 [scale] 即完成
     * 整元素缩放;其余属性原样透传(链式返回本包装,保证后续调用仍走缩放)。
     */
    private class ScaledVertexConsumer(
        private val delegate: VertexConsumer,
        private val scale: Float,
    ) : VertexConsumer {
        override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer {
            delegate.addVertex(x * scale, y * scale, z)
            return this
        }

        override fun setColor(r: Int, g: Int, b: Int, a: Int): VertexConsumer {
            delegate.setColor(r, g, b, a)
            return this
        }

        override fun setColor(color: Int): VertexConsumer {
            delegate.setColor(color)
            return this
        }

        override fun setUv(u: Float, v: Float): VertexConsumer {
            delegate.setUv(u, v)
            return this
        }

        override fun setUv1(u: Int, v: Int): VertexConsumer {
            delegate.setUv1(u, v)
            return this
        }

        override fun setUv2(u: Int, v: Int): VertexConsumer {
            delegate.setUv2(u, v)
            return this
        }

        override fun setNormal(x: Float, y: Float, z: Float): VertexConsumer {
            delegate.setNormal(x, y, z)
            return this
        }

        override fun setLineWidth(width: Float): VertexConsumer {
            delegate.setLineWidth(width)
            return this
        }

        override fun setUv3(u: Float, v: Float): VertexConsumer {
            delegate.setUv3(u, v)
            return this
        }
    }

    /** 绘制阶段:像素正交投影 + 绑定主渲染目标 + 逐 draw 提交(照抄原版 executeDrawRange/executeDraw)。 */
    private fun draw() {
        if (draws.isEmpty()) return
        val windowState = mc.gameRenderer.gameRenderState().windowRenderState
        // 1:1 像素投影(不除 guiScale)
        guiProjection.setupOrtho(1000.0f, 11000.0f, windowState.width.toFloat(), windowState.height.toFloat(), true)
        RenderSystem.setProjectionMatrix(guiProjectionMatrixBuffer.getBuffer(guiProjection), ProjectionType.ORTHOGRAPHIC)
        val mainRenderTarget = mc.gameRenderer.mainRenderTarget()
        val dynamicTransforms = RenderSystem.getDynamicUniforms().writeTransform(Matrix4f().setTranslation(0.0f, 0.0f, -11000.0f))
        RenderSystem.getDevice()
            .createCommandEncoder()
            .createRenderPass(
                { "Compose GUI" },
                mainRenderTarget.getColorTextureView()!!,
                Optional.empty(),
                if (mainRenderTarget.hasDepth()) mainRenderTarget.getDepthTextureView()!! else null,
                OptionalDouble.empty(),
            )
            .use { renderPass ->
                RenderSystem.bindDefaultUniforms(renderPass)
                renderPass.setUniform("DynamicTransforms", dynamicTransforms)
                for (drawState in draws) {
                    executeDraw(drawState, renderPass)
                }
            }
        //  修复:setProjectionMatrix 是全局渲染状态。Compose 画完后恢复原版
        // guiscale 投影,避免影响随后的原版 GUI 段(draw() 会重设自身投影,
        // 此处恢复为防御性保留,保证后续原版 HUD/F3 段投影正确)。
        restoreVanillaProjection(windowState)
    }

    /** 恢复原版 GUI 的 guiscale 正交投影(width/guiScale),供后续 HUD(after-blur)段使用。 */
    private fun restoreVanillaProjection(windowState: WindowRenderState) {
        val guiScale = windowState.guiScale.toFloat().coerceAtLeast(1f)
        guiProjection.setupOrtho(1000.0f, 11000.0f, windowState.width.toFloat() / guiScale, windowState.height.toFloat() / guiScale, true)
        RenderSystem.setProjectionMatrix(guiProjectionMatrixBuffer.getBuffer(guiProjection), ProjectionType.ORTHOGRAPHIC)
    }

    private fun executeDraw(drawState: Draw, renderPass: RenderPass) {
        val executeInfo = vertexBuffer.getExecuteInfo(drawState.draw) ?: return
        val pipeline = drawState.pipeline
        renderPass.setPipeline(ComposePipelineCache.compiled(pipeline))
        renderPass.setVertexBuffer(0, executeInfo.vertexBuffer().slice())
        val scissorArea = drawState.scissorArea
        if (scissorArea != null) {
            enableScissor(scissorArea, renderPass)
        } else {
            renderPass.disableScissor()
        }
        val textureSetup = drawState.textureSetup
        if (textureSetup.texure0() != null) {
            renderPass.setUniform("Sampler0", textureSetup.texure0(), textureSetup.sampler0())
        }
        if (textureSetup.texure1() != null) {
            renderPass.setUniform("Sampler1", textureSetup.texure1(), textureSetup.sampler1())
        }
        if (textureSetup.texure2() != null) {
            renderPass.setUniform("Sampler2", textureSetup.texure2(), textureSetup.sampler2())
        }
        renderPass.setIndexBuffer(executeInfo.indexBuffer(), executeInfo.indexType())
        renderPass.drawIndexed(executeInfo.indexCount(), 1, executeInfo.firstIndex(), executeInfo.baseVertex(), 0)
    }

    /**
     * 像素级 scissor 直传(不乘 guiScale、不截断)。
     *
     * MC 的 RenderPass.enableScissor 要求 scissor 落在 renderArea(全屏)内,否则抛 IAE,
     * 因此先钳制到窗口;退化(空/越界)直接 disableScissor。
     * y 轴翻转:MC scissor 原点在左上,enableScissor 的 y 以纹理底部为原点。
     */
    private fun enableScissor(rectangle: ScreenRectangle, renderPass: RenderPass) {
        val window = mc.gameRenderer.gameRenderState().windowRenderState
        val left = max(0, min(rectangle.left(), window.width))
        val top = max(0, min(rectangle.top(), window.height))
        val right = max(0, min(rectangle.right(), window.width))
        val bottom = max(0, min(rectangle.bottom(), window.height))
        if (right <= left || bottom <= top) {
            renderPass.disableScissor()
            return
        }
        renderPass.enableScissor(left, window.height - bottom, right - left, bottom - top)
    }

    /** 一个分组 draw:pipeline/scissor/textureSetup 与顶点缓冲 draw 的绑定 */
    private class Draw(
        val draw: StagedVertexBuffer.Draw,
        val pipeline: RenderPipeline,
        val textureSetup: TextureSetup,
        val scissorArea: ScreenRectangle?,
    )

    /**
     *  批次合并产物:(page, scissor) 相同的连续 gui_text run 合并为单个
     * 提交元素。顶点已是**世界坐标**(追加时按各自 pose 预变换,与
     * `addVertexWith2DPose` 逐位一致),buildVertices 直接以恒等位姿写出。
     * bounds = 世界包围盒与 scissor 求交(对齐 [GuiGlyphRenderState] 语义)。
     */
    private class MergedTextRenderState(
        private val vertices: FloatArray,
        private val colors: IntArray,
        private val scissor: ScreenRectangle?,
        private val pageIndex: Int,
    ) : GuiElementRenderState {

        override fun pipeline(): RenderPipeline = MinecraftGuiText.pipeline

        override fun textureSetup(): TextureSetup = GlyphAtlas.textureSetup(pageIndex)

        override fun scissorArea(): ScreenRectangle? = scissor

        override fun buildVertices(vertexConsumer: VertexConsumer) {
            var i = 0
            var vi = 0
            while (i + 4 <= vertices.size) {
                vertexConsumer
                    .addVertex(vertices[i], vertices[i + 1], 0.0f)
                    .setUv(vertices[i + 2], vertices[i + 3])
                    .setColor(colors[vi])
                vi++
                i += 4
            }
        }

        override fun bounds(): ScreenRectangle {
            if (vertices.isEmpty()) return ScreenRectangle(0, 0, 0, 0)
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var i = 0
            while (i + 4 <= vertices.size) {
                val x = vertices[i]
                val y = vertices[i + 1]
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
                i += 4
            }
            // 世界坐标无需再变换;floor/ceil 保守取整后与 scissor 求交
            val world = ScreenRectangle(
                kotlin.math.floor(minX).toInt(),
                kotlin.math.floor(minY).toInt(),
                kotlin.math.ceil(maxX - minX).toInt(),
                kotlin.math.ceil(maxY - minY).toInt(),
            )
            return scissor?.intersection(world) ?: world
        }
    }

    companion object {
        /** 物品离屏渲染器缓存上限(LRU 淘汰,防显存泄漏) */


        /**
         * 当前打开的 Compose 屏渲染器([ComposeScreen] init/removed 维护,渲染线程读写)。
         * [moe.forpleuvoir.compose_minecraft.mixin.GuiRendererMixin] 在 GuiRenderer.render
         * 的 draw() 调用之前读取:非 null 时先提交 Compose 内容(并恢复原版投影),
         * 原版 guiRenderer 随后绘制 —— F3 调试覆盖层画在 Compose 之上。
         */
        @JvmStatic
        var active: ComposeGuiRenderer? = null
            private set

        @JvmStatic
        fun register(renderer: ComposeGuiRenderer) {
            active = renderer
        }

        @JvmStatic
        fun unregister(renderer: ComposeGuiRenderer) {
            if (active === renderer) active = null
        }
    }
}

/**
 * 将调制色预乘 alpha:物品图集走 [RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA]
 * 预乘 alpha 管线,顶点色作为采样结果乘数,RGB 必须与 alpha 同步缩放 —— 否则单独降 alpha
 * 会发白(覆盖率下降但颜色贡献未降)。alpha == 0xFF 时恒等(不影响纯白/不透明染色)。
 */
internal fun Int.premultipliedForPipeline(): Int {
    val a = (this ushr 24) and 0xFF
    if (a == 0xFF) return this
    val r = ((this ushr 16) and 0xFF) * a / 255
    val g = ((this ushr 8) and 0xFF) * a / 255
    val b = (this and 0xFF) * a / 255
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

/** GUI 单位矩形 × scale → 像素矩形(左/上 floor、右/下 ceil,保守覆盖不裁边) */
private fun ScreenRectangle.scaled(s: Float): ScreenRectangle {
    val l = kotlin.math.floor(left() * s).toInt()
    val t = kotlin.math.floor(top() * s).toInt()
    val r = kotlin.math.ceil(right() * s).toInt()
    val b = kotlin.math.ceil(bottom() * s).toInt()
    return ScreenRectangle(l, t, r - l, b - t)
}
