package com.usemagpie.app.core

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.min

/**
 * 悬浮图标：呼吸光晕 + 状态色内圈 + 简笔喜鹊。
 *
 * 设计要点：
 *  - 动画只在 attached 且可见时运行，detached/不可见立即停（省电）；
 *  - 用 postInvalidateOnAnimation 而非固定 60fps，交给系统 vsync 节流；
 *  - 自绘（Canvas），零第三方依赖，APK 体积不增。
 *
 * 状态语义：运行中=绿、启动中=琥珀、异常=红。颜色跟随状态切换，动画不中断。
 */
class OverlayBadge(ctx: Context) : View(ctx) {

    enum class State { RUNNING, STARTING, ERROR }

    /** 呼吸相位 0f..1f，循环。 */
    private var pulse = 0f
    private var animator: ValueAnimator? = null

    private var state: State = State.RUNNING

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
    }
    private val birdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val tmpRect = RectF()
    private val birdPath = Path()

    init {
        // 让 View 本身透明背景，圆形部分靠 onDraw 画
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun setState(s: State) {
        if (state == s) return
        state = s
        invalidate()
    }

    // ---- 动画生命周期：只在真正可见时跑 ----

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startPulse()
    }

    override fun onDetachedFromWindow() {
        stopPulse()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startPulse() else stopPulse()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) startPulse() else stopPulse()
    }

    private fun startPulse() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1800L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                pulse = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun stopPulse() {
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val accent = when (state) {
            State.RUNNING -> Color.parseColor("#34C759")   // iOS 绿
            State.STARTING -> Color.parseColor("#FF9F0A")  // 琥珀
            State.ERROR -> Color.parseColor("#FF453A")     // 红
        }

        // 外圈光晕：半径 0.72R..0.96R 呼吸，透明度 0.42..0.10
        val maxR = min(w, h) / 2f
        val haloR = maxR * (0.72f + 0.24f * pulse)
        val haloAlpha = (0.42f - 0.32f * pulse).coerceIn(0f, 1f)
        haloPaint.color = accent
        haloPaint.alpha = (haloAlpha * 255).toInt()
        canvas.drawCircle(cx, cy, haloR, haloPaint)

        // 内圈实心：半径 0.58R，带一点不透明度让背景透出来
        corePaint.color = accent
        corePaint.alpha = 235
        canvas.drawCircle(cx, cy, maxR * 0.58f, corePaint)

        // 细描边：比内圈略亮，勾出边缘
        ringPaint.color = Color.WHITE
        ringPaint.alpha = 60
        canvas.drawCircle(cx, cy, maxR * 0.58f, ringPaint)

        // 中心简笔喜鹊：一条「展翅」曲线（身体+两翼），白色圆头点。
        birdPaint.color = Color.WHITE
        birdPaint.alpha = 245
        val s = maxR * 0.54f
        birdPath.reset()
        // 左翼：从中心向左下再翘起
        birdPath.moveTo(cx, cy + s * 0.10f)
        birdPath.cubicTo(
            cx - s * 0.34f, cy + s * 0.16f,
            cx - s * 0.66f, cy - s * 0.02f,
            cx - s * 0.78f, cy - s * 0.30f,
        )
        // 右翼：对称
        birdPath.moveTo(cx, cy + s * 0.10f)
        birdPath.cubicTo(
            cx + s * 0.34f, cy + s * 0.16f,
            cx + s * 0.66f, cy - s * 0.02f,
            cx + s * 0.78f, cy - s * 0.30f,
        )
        // 尾：中心向下收一笔
        birdPath.moveTo(cx, cy + s * 0.10f)
        birdPath.lineTo(cx, cy + s * 0.52f)
        canvas.drawPath(birdPath, birdPaint)
        // 头：中心上方小实心圆
        canvas.drawCircle(cx, cy - s * 0.16f, s * 0.15f, birdPaint)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
