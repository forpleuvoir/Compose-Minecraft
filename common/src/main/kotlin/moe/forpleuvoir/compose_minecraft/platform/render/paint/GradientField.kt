package moe.forpleuvoir.compose_minecraft.platform.render.paint

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RadialGradientShaderData
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.SweepGradientShaderData
import androidx.compose.ui.graphics.TileMode
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * 渐变场 —— 把着色器抽象成「局部坐标 → 归一化参数 t」的标量场,外加颜色映射在 t 空间的
 * 全部分段断点。
 *
 * ## 为什么需要这个概念
 *
 * 平台没有逐像素着色器:渐变是**在三角化顶点上采样**([ColorEvaluator.gradientVertexColors])、
 * 再由 GPU 做逐三角形线性插值得到的。这只在「颜色场在每个三角形内部是仿射的」时精确。
 *
 * - 线性渐变:t 场本身是仿射的 → 顶点插值精确;
 * - **径向 / 扫描渐变:t 场是非线性的**(t = 距离/半径、t = 角度/2π) → 顶点插值严重失真。
 *
 * 失真的具体形态由填充网格的形状决定:三角化的顶点**全部落在轮廓上**,环厚内部没有任何
 * 采样点。于是外圈顶点全取到末色标、内圈顶点全取到首色标,中间被跨环的大三角形线性连起来
 * —— 径向渐变退化成「大片纯色 + 内缘一条窄淡出带」。HS 径向菜单的轮盘就是这样坏掉的
 * (实测:alpha 在内弧外 75px 就饱和到 1.0,而正确渐变应在内弧到外弧的 285px 上线性爬升)。
 *
 * 因此 `GeometryTessellator` 必须**感知着色器**:填充网格要沿色标等值线切分(保住台阶的
 * 锐利),并按 t 场的非线性误差自适应补内部顶点(保住曲线的平滑)。本类就是它看到的那份
 * 「着色器信息」—— 与 `Sink.aaScale` 同级,由回放端在每条命令前设置。
 *
 * ## 语义约定
 *
 * - [t] 与 [ColorEvaluator.gradientVertexColors] 的采样口径**逐字一致**(同一公式、同一
 *   钳制),否则切分线会与实际着色错位;
 * - 切分点只决定**几何**;顶点色仍由回放端按顶点位置重新采样。所以场内部可以自由做角度
 *   解缠(sweep 跨 ±π 接缝)而不影响着色正确性 —— 见 [wraps];
 * - 线性渐变与纯色**不建场**(返回 null):线性渐变 t 场仿射,顶点插值已精确;而且
 *   [ColorEvaluator.gradientVertexColors] 对线性渐变有一段**依赖顶点包围盒**的退化方向
 *   修正(`|dx| > boxW × 4` 时改写方向向量),场无法在三角化前复现,强行切分反而与实际
 *   着色错位。跨色标台阶由回放端既有的条带细分策略近似。
 */
internal class GradientField private constructor(
    private val cx: Float,
    private val cy: Float,
    private val radius: Float,
    private val sweep: Boolean,
    private val stops: FloatArray,
    private val tileMode: TileMode,
) {

    /** t 场是否在接缝处跳变(sweep 的 ±π 接缝):比较等值线前必须先解缠 */
    val wraps: Boolean get() = sweep

    /** 局部坐标处的归一化参数 t(口径同 [ColorEvaluator.gradientVertexColors]) */
    fun t(x: Float, y: Float): Float {
        val dx = x - cx
        val dy = y - cy
        return if (sweep) {
            var v = atan2(dy, dx) / (2.0f * PI.toFloat()) + 0.5f
            if (v < 0f) v += 1f
            v
        } else {
            sqrt(dx * dx + dy * dy) / radius
        }
    }

    /**
     * 收集落在开区间 (tMin, tMax) 内的全部分段断点,升序写入 [out] 并返回个数
     * (缓冲区满则截断,调用方应保证 [out] 容量 ≥ [MAX_BREAKS])。
     *
     * 断点来源:
     * - 色标位置 [stops](颜色映射在此处换段,跨段三角形必须切开,否则台阶被抹成斜坡);
     * - Repeated / Mirror 平铺引入的整数 t(颜色在此处折返);
     * - sweep 的 ±π 接缝(t = 0 / 1,角度场在此处跳变)。
     */
    fun collectBreaks(tMin: Float, tMax: Float, out: FloatArray): Int {
        var n = 0
        val cap = out.size
        for (s in stops) if (s > tMin && s < tMax && n < cap) out[n++] = s
        if (tileMode == TileMode.Repeated || tileMode == TileMode.Mirror) {
            var k = floor(tMin) + 1f
            while (k < tMax && n < cap) {
                out[n++] = k
                k += 1f
            }
        }
        if (sweep) {
            if (0f > tMin && 0f < tMax && n < cap) out[n++] = 0f
            if (1f > tMin && 1f < tMax && n < cap) out[n++] = 1f
        }
        // 插入排序(断点数量个位数)
        for (i in 1 until n) {
            val v = out[i]
            var j = i - 1
            while (j >= 0 && out[j] > v) {
                out[j + 1] = out[j]
                j--
            }
            out[j + 1] = v
        }
        return n
    }

    companion object {

        /** 断点缓冲区容量(色标数 + 平铺整数断点) */
        const val MAX_BREAKS = 96

        /**
         * 由 `paint.shader` 构造渐变场;**线性渐变与纯色返回 null**(理由见类文档)。
         */
        fun of(shader: Shader?): GradientField? = when (shader) {
            is RadialGradientShaderData -> GradientField(
                cx = shader.center.x,
                cy = shader.center.y,
                radius = shader.radius.coerceAtLeast(1e-6f),
                sweep = false,
                stops = stopsOf(shader.colors, shader.colorStops),
                tileMode = shader.tileMode,
            )

            is SweepGradientShaderData  -> GradientField(
                cx = shader.center.x,
                cy = shader.center.y,
                radius = 1f,
                sweep = true,
                stops = stopsOf(shader.colors, shader.colorStops),
                // ColorEvaluator 对 sweep 恒按 Clamp 采样
                tileMode = TileMode.Clamp,
            )

            else                        -> null
        }

        /** 颜色映射在 t 空间的断点:有 colorStops 用之,否则按色标数均匀分布 */
        private fun stopsOf(colors: List<Color>, colorStops: List<Float>?): FloatArray {
            if (colorStops != null && colorStops.size >= 2) {
                val sorted = colorStops.sorted()
                val out = FloatArray(sorted.size)
                var n = 0
                for (v in sorted) if (n == 0 || v != out[n - 1]) out[n++] = v
                return if (n == out.size) out else out.copyOf(n)
            }
            val count = colors.size
            if (count < 2) return FloatArray(0)
            return FloatArray(count) { it.toFloat() / (count - 1) }
        }
    }
}
