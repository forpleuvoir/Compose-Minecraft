package moe.forpleuvoir.compose_minecraft.platform.render.pip

import moe.forpleuvoir.compose_minecraft.platform.render.pipeline.premultipliedForPipeline
import moe.forpleuvoir.compose_minecraft.mc

import com.mojang.blaze3d.platform.Lighting
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.device.GpuDevice
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import com.mojang.blaze3d.ProjectionType
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.gui.render.GuiRenderer
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.renderer.Projection
import net.minecraft.client.renderer.ProjectionMatrixBuffer
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.SubmitNodeStorage
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher
import net.minecraft.client.renderer.state.gui.BlitRenderState
import net.minecraft.client.renderer.state.gui.GuiElementRenderState
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.texture.OverlayTexture
import moe.forpleuvoir.compose_minecraft.platform.render.state.BlockRenderState
import net.minecraft.client.renderer.block.BlockAndTintGetter
import net.minecraft.client.renderer.block.FluidRenderer
import net.minecraft.client.renderer.chunk.ChunkSectionLayer
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.world.level.CardinalLighting
import net.minecraft.world.level.ColorResolver
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.lighting.LevelLightEngine
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.level.material.Fluids
import org.joml.Matrix3x2f
import org.joml.Vector4fc
import java.util.Optional
import java.util.OptionalDouble

/** 假关卡的方块染色:原版平原水色(ARGB,不透明);`ARGB.scaleRGB` 保留 alpha,不能给 RGB。 */
private const val WATER_TINT_ARGB = -0xC0891C

/**
 * 方块画中画渲染器(骨架参照 [ComposeOversizedEntityRenderer] / [ComposeOversizedItemRenderer],
 * 即原版 `PictureInPictureRenderer` 主流程):把 `BlockState` 解析出的方块模型
 * (+ 可选方块实体)渲染进独立 PIP 纹理,再 blit 到 Compose 渲染器(1:1 像素管道)。
 *
 * MC 26.3 的 GUI PIP 渲染器只有 Banner / Book / Entity / ProfilerChart / Skin /
 * OversizedItem,**没有方块** —— 本器补上这一块。
 *
 * 与物品通道的差异:物品走 `ItemStack` → item model(方块状态变体丢失),
 * 本器直接 submit [net.minecraft.client.renderer.block.BlockModelRenderState],
 * 由 `BlockModelResolver` 按 `BlockState` 解析,变体 / multipart / 染色 / 自发光 /
 * cutout·translucent 全部保留。
 *
 * 光照用 [Lighting.Entry.ITEMS_3D](与物品栏里的 3D 方块一致);`externalLightCoords`
 * 传满亮 15728880 —— GUI 预览不做世界光照,自发光方块由
 * `BlockModelRenderState.blockLightCoords` 自行抬升。
 */
class ComposeBlockRenderer(
    private val emitElement: (GuiElementRenderState) -> Unit,
) {
    private var texture: GpuTexture? = null
    private var textureView: GpuTextureView? = null
    private var depthTexture: GpuTexture? = null
    private var depthTextureView: GpuTextureView? = null

    private val projection = Projection()

    private val projectionMatrixBuffer = ProjectionMatrixBuffer("compose-pip-block")

    private val submitNodeStorage = SubmitNodeStorage()

    /**
     * 方块实体 submit 用的相机状态:方块实体渲染器会读 `camera.pos` 做 LOD / 距离判定,
     * 给一个「正对方块中心」的假相机,避免用世界相机导致远处方块被裁掉。
     */
    private val cameraRenderState = CameraRenderState().apply { initialized = true }

    private var modelOnTextureIdentity: Any? = null

    /**
     * 光照探针状态:任取一个 `emissiveRendering()` 为 true 的方块状态
     * (见 [IsolatedFluidLevel] 为什么要它)。按候选顺序取第一个真的自发光,
     * 映射变更导致候选全失效时退化为 MAGMA_BLOCK(最坏结果:流体偏暗,不崩)。
     */
    private val emissiveProbeState: BlockState by lazy {
        listOf(Blocks.MAGMA_BLOCK, Blocks.GLOWSTONE, Blocks.SEA_LANTERN, Blocks.SHROOMLIGHT, Blocks.LAVA)
            .firstOrNull { it.defaultBlockState().emissiveRendering() }
            ?.defaultBlockState()
            ?: Blocks.MAGMA_BLOCK.defaultBlockState()
    }

    /**
     * 原版 `PictureInPictureRenderer.prepare` 主流程:渲染进 PIP 纹理后 blit 提交。
     *
     * @param pose Compose 布局矩阵(定位方块到实际屏幕位置)
     */
    fun prepare(
        state: BlockRenderState,
        featureRenderDispatcher: FeatureRenderDispatcher,
        guiScale: Int,
        color: Int = -1,
        pose: Matrix3x2f = Matrix3x2f(),
    ) {
        val width = state.size.width * guiScale
        val height = state.size.height * guiScale
        if (width <= 0 || height <= 0) return
        val needsResize = texture == null || texture!!.getWidth(0) != width || texture!!.getHeight(0) != height
        if (!needsResize && textureIsReadyToBlit(state)) {
            blitTexture(state, color, pose)
            return
        }
        prepareTexturesAndProjection(needsResize, width, height)
        val modelViewStack = RenderSystem.getModelViewStack()
        modelViewStack.pushMatrix()
        val poseStack = PoseStack()
        poseStack.translate(width / 2f, height / 2f, 0f)
        // 方块 1 单位 = state.scale 像素(scale = size × fill),铺满离屏纹理
        val scale = guiScale * state.scale
        poseStack.scale(scale, scale, -scale)
        renderToTexture(state, poseStack)
        featureRenderDispatcher.prepareFrame(submitNodeStorage).use { frame ->
            RenderSystem.getDevice()
                .createCommandEncoder()
                .createRenderPass(
                    { "Compose PIP" },
                    textureView!!,
                    Optional.empty<Vector4fc>(),
                    depthTextureView,
                    OptionalDouble.empty(),
                )
                .use { renderPass ->
                    RenderSystem.bindDefaultUniforms(renderPass)
                    FeatureRenderDispatcher.renderAllFeatures(renderPass, frame)
                }
        }
        modelViewStack.popMatrix()
        blitTexture(state, color, pose)
    }

    /**
     * 渲染进离屏纹理:Y 翻转(与 item / entity 渲染器一致,blit 的 v 坐标 (0,1,1,0) 负责回正,
     * 省略会倒立)+ 3D 物品光照 + 位移 / 旋转 + 方块模型与方块实体 submit。
     *
     * 方块模型占 `[0,1]³`,最后平移 `-0.5` 让它**绕中心旋转并对齐离屏纹理中心**
     * (与实体渲染器按半高平移同理);顺序不能换 —— 变换矩阵按调用顺序左乘,
     * 最后调用的最先作用于顶点。
     */
    private fun renderToTexture(state: BlockRenderState, poseStack: PoseStack) {
        poseStack.scale(1f, -1f, -1f)
        mc.gameRenderer.lighting().setupFor(Lighting.Entry.ITEMS_3D)
        poseStack.translate(0f, state.offsetY, 0f)
        poseStack.rotate(state.rotation)
        poseStack.translate(-0.5f, -0.5f, -0.5f)
        val collector = submitNodeStorage as SubmitNodeCollector
        if (!state.blockModelRenderState.isEmpty) {
            state.blockModelRenderState.submit(poseStack, collector, 15728880, OverlayTexture.NO_OVERLAY, 0)
        }
        // 流体旁路:BlockModelSet 不含流体,水/岩浆/模组自定义流体走 FluidRenderer
        val blockState = state.blockState
        if (blockState != null) {
            val fluidState = blockState.fluidState
            if (!fluidState.isEmpty) submitFluid(blockState, fluidState, poseStack, collector)
        }
        val beState = state.blockEntityRenderState
        if (beState != null) {
            mc.blockEntityRenderDispatcher.submit(beState, poseStack, collector, cameraRenderState)
        }
        modelOnTextureIdentity = state.identityKey
    }

    /**
     * 流体旁路:`BlockModelResolver` 走的 `BlockModelSet` 不含流体,原版流体由
     * `FluidStateModelSet` + [FluidRenderer] 写进 chunk-section 顶点缓冲(不走 RenderType)。
     * 这里经 `submitCustomGeometry` 把它桥到本渲染器的 `SubmitNodeCollector`:
     *
     * - **RenderType**:chunk 地形不用 RenderType,但 `RenderPipelines.SOLID_BLOCK` /
     *   `CUTOUT_BLOCK` / `TRANSLUCENT_BLOCK` 对应的 `RenderTypes.*MovingBlock()`
     *   绑的正是 `TextureAtlas.LOCATION_BLOCKS` + lightmap,顶点格式与
     *   [FluidRenderer] 的 `addVertex(x,y,z,color,u,v,overlay,light,nx,ny,nz)` 匹配;
     * - **坐标**:`tesselate` 写的是「方块位于 pos」的局部坐标,传 [BlockPos.ZERO]
     *   即落在 `[0,1]³`。**注意 `submitCustomGeometry` 回调拿到的 `buffer` 未应用
     *   `pose`**(`CustomFeatureRenderer.buildGroup` 只做分组,pose 是回调参数、
     *   由回调自己作用),必须经 [PoseVertexConsumer] 包装,否则几何留在 `[0,1]³`
     *   单位空间里 —— 离屏纹理是像素空间,整块流体只占左上角 1 个像素,等于不可见;
     * - **光照**:见 [IsolatedFluidLevel]。
     */
    private fun submitFluid(
        blockState: BlockState,
        fluidState: FluidState,
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
    ) {
        val modelManager = mc.modelManager
        val fluidModels = modelManager.fluidStateModelSet
        val renderType = when (fluidModels.get(fluidState).layer()) {
            ChunkSectionLayer.SOLID      -> RenderTypes.solidMovingBlock()
            ChunkSectionLayer.CUTOUT     -> RenderTypes.cutoutMovingBlock()
            ChunkSectionLayer.TRANSLUCENT -> RenderTypes.translucentMovingBlock()
        }
        val renderer = FluidRenderer(fluidModels)
        val level = IsolatedFluidLevel(BlockPos.ZERO, emissiveProbeState)
        collector.submitCustomGeometry(poseStack, renderType) { pose, buffer ->
            // 一次 tesselate 只会要一个 buffer(流体只落在一个 ChunkSectionLayer),
            // 包装实例复用即可,不必在 getBuilder 里逐次 new。
            val positioned = PoseVertexConsumer(buffer, pose)
            renderer.tesselate(level, BlockPos.ZERO, { _ -> positioned }, blockState, fluidState)
        }
    }

    /**
     * 把 [pose] 作用到顶点的 [VertexConsumer] 包装。
     *
     * `SubmitNodeCollector.submitCustomGeometry` 的回调是
     * `render(pose: PoseStack.Pose, buffer: VertexConsumer)` —— pose **不会**被
     * 自动应用(`CustomFeatureRenderer.buildGroup` 逐个提交调回调,buffer 是
     * 按 RenderType 共享的顶点缓冲,里面没有任何矩阵变换)。而 [FluidRenderer]
     * 逐顶点调的是 11 参 `addVertex(x,y,z,color,u,v,overlay,light,nx,ny,nz)`,
     * 坐标是方块局部 `[0,1]³`,不包装就会落在像素空间的左上角 1 个像素内。
     *
     * 只需覆写 `addVertex(FFF)` 与 `setNormal(FFF)`:11 参 `addVertex` 是接口
     * default 方法,内部 `this.addVertex(x,y,z)...setNormal(nx,ny,nz)`,
     * 会动态分派到这里的覆写。
     */
    private class PoseVertexConsumer(
        private val delegate: VertexConsumer,
        private val pose: PoseStack.Pose,
    ) : VertexConsumer {
        override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer {
            delegate.addVertex(pose.pose(), x, y, z)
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

        override fun setUv3(x: Float, y: Float): VertexConsumer {
            delegate.setUv3(x, y)
            return this
        }

        override fun setNormal(x: Float, y: Float, z: Float): VertexConsumer {
            delegate.setNormal(pose, x, y, z)
            return this
        }

        override fun setLineWidth(width: Float): VertexConsumer {
            delegate.setLineWidth(width)
            return this
        }
    }

    /**
     * 孤立方块的假 `BlockAndTintGetter`:邻格全 AIR / EMPTY(六面全画、不被遮挡),
     * 自身与正上方返回**自发光**状态。
     *
     * 为什么靠自发光而不是造光照引擎:`FluidRenderer.getLightCoords` 内部调
     * `LightCoordsUtil.getLightCoords(level, pos)`,后者第一件事就是
     * `if (state.emissiveRendering()) return 15728880` —— 满亮。
     * 自身位置只被光照查询读到(`tesselate` 的邻格判定走 `pos.relative(...)`),
     * 所以把 `pos` / `pos.above()` 换成自发光状态既拿到满亮,又不影响面剔除。
     * `LevelLightEngine.EMPTY` 因此完全没被用到。
     */
    private class IsolatedFluidLevel(
        private val selfPos: BlockPos,
        private val lightProbeState: BlockState,
    ) : BlockAndTintGetter {
        override fun cardinalLighting(): CardinalLighting = CardinalLighting.DEFAULT
        override fun getLightEngine(): LevelLightEngine = LevelLightEngine.EMPTY
        /** 水色染色源走 `BiomeColors.getAverageWaterColor` → 这里;给原版平原水色(ARGB,不透明)。 */
        override fun getBlockTint(pos: BlockPos, color: ColorResolver): Int = WATER_TINT_ARGB
        override fun getBlockEntity(pos: BlockPos): BlockEntity? = null
        override fun getBlockState(pos: BlockPos): BlockState =
            if (pos == selfPos || pos == selfPos.above()) lightProbeState else Blocks.AIR.defaultBlockState()

        override fun getFluidState(pos: BlockPos): FluidState = Fluids.EMPTY.defaultFluidState()
        override fun getHeight(): Int = 0
        override fun getMinY(): Int = 0
    }

    /** 原版 `PictureInPictureRenderer.blitTexture`,输出经 [emitElement] 提交到 Compose 渲染器。 */
    private fun blitTexture(state: BlockRenderState, color: Int, pose: Matrix3x2f) {
        emitElement(
            BlitRenderState(
                RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA,
                TextureSetup.singleTexture(textureView!!, RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST)),
                pose,
                state.x,
                state.y,
                state.x + state.size.width,
                state.y + state.size.height,
                0f, 1f, 1f, 0f,
                color.premultipliedForPipeline(),
                state.scissorArea,
                null,
            )
        )
    }

    /**
     * 纹理可复用判定:方块状态 / 旋转 / 尺寸都没变(identityKey 相同)才复用。
     *
     * 三种必须重绘的情况:
     * - [BlockRenderState.animated] —— 模型含动画纹理(流体 / 火焰等),复用会停在第一帧;
     * - 带方块实体 —— 方块实体动画(箱子开合 / 旗帜飘动 / 告示牌编辑)不在模型里;
     * - 其余纯静态方块模型才跨帧复用。
     */
    private fun textureIsReadyToBlit(state: BlockRenderState): Boolean =
        !state.animated && state.blockEntityRenderState == null && state.identityKey != null &&
            state.identityKey == modelOnTextureIdentity

    private fun prepareTexturesAndProjection(needsResize: Boolean, width: Int, height: Int) {
        if (texture != null && needsResize) {
            texture!!.close()
            texture = null
            textureView!!.close()
            textureView = null
            depthTexture!!.close()
            depthTexture = null
            depthTextureView!!.close()
            depthTextureView = null
        }
        val device: GpuDevice = RenderSystem.getDevice()
        if (texture == null) {
            texture = device.createTexture({ "Compose block texture" }, 13, GpuFormat.RGBA8_UNORM, width, height, 1, 1)
            textureView = device.createTextureView(texture!!)
            depthTexture = device.createTexture({ "Compose block depth texture" }, 9, GpuFormat.D32_FLOAT, width, height, 1, 1)
            depthTextureView = device.createTextureView(depthTexture!!)
        }
        device.createCommandEncoder().clearColorAndDepthTextures(texture!!, GuiRenderer.CLEAR_COLOR, depthTexture!!, 0.0)
        projection.setupOrtho(-1000f, 1000f, width.toFloat(), height.toFloat(), true)
        RenderSystem.setProjectionMatrix(projectionMatrixBuffer.getBuffer(projection), ProjectionType.ORTHOGRAPHIC)
    }

    /** 本帧是否被使用(原版同名的帧末清理语义):帧末据此释放没被用到的纹理。 */
    var usedOnThisFrame: Boolean = false
        private set

    fun markUsedOnThisFrame() {
        usedOnThisFrame = true
    }

    fun resetUsedOnThisFrame() {
        usedOnThisFrame = false
    }

    /** 释放全部 GPU 纹理资源(缓存淘汰时调用,防显存泄漏)。 */
    fun close() {
        texture?.let { it.close(); texture = null }
        textureView?.let { it.close(); textureView = null }
        depthTexture?.let { it.close(); depthTexture = null }
        depthTextureView?.let { it.close(); depthTextureView = null }
        projectionMatrixBuffer.close()
    }
}
