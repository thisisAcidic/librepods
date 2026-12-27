package me.kavishdevar.librepods.presentation.overlays

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import me.kavishdevar.librepods.R

/** A black pill that grows out of the camera, shows what happened to the AirPods and shrinks back. A tap shows all batteries. */
class DynamicIsland(
    private val context: Context,
    private val isEnabled: () -> Boolean,
    private val onStatusIconsHidden: (Boolean) -> Unit,
    private val onOpen: () -> Unit
) {
    data class Level(
        val component: Int, val label: String, val shortLabel: String, val image: Int, val percent: Int, val charging: Boolean
    )

    /** [tinted] is set for icons, which are drawn in white, and not for pictures. */
    data class Content(
        val image: Int, val tinted: Boolean, val caption: String, val title: String, val level: Int, val levels: List<Level>
    )

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val collapse = Runnable { animateTo(COLLAPSED) }
    private val remove = Runnable {
        view?.let(windowManager::removeView)
        view = null
    }
    private var view: IslandView? = null
    private var onClosing: () -> Unit = {}

    /** Nothing can be drawn over the lock screen, and in landscape the camera is at the side. */
    fun canShow() = isEnabled() && Settings.canDrawOverlays(context) &&
        context.getSystemService(PowerManager::class.java).isInteractive &&
        !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
        context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    /** [onClosing] is called when the island starts to shrink. */
    fun show(content: Content, onClosing: () -> Unit) {
        handler.post {
            this.onClosing = onClosing
            handler.removeCallbacks(remove)
            val island = view ?: IslandView().also {
                view = it
                windowManager.addView(it, layoutParams(CARD))
            }
            onStatusIconsHidden(true)
            island.content = content
            if (island.target != DETAILS) animateTo(CARD)
        }
    }

    fun close() {
        handler.post { animateTo(COLLAPSED) }
    }

    private fun animateTo(state: Float) {
        val island = view ?: return
        handler.removeCallbacks(collapse)
        if (state == COLLAPSED && island.target == COLLAPSED) return
        if (state == DETAILS) windowManager.updateViewLayout(island, layoutParams(DETAILS))
        island.animateTo(state)
        if (state == COLLAPSED) {
            onStatusIconsHidden(false)
            onClosing()
            // The system needs a moment to show its capsule, until then the pill stays in its place.
            handler.postDelayed(remove, REMOVE_DELAY_MS)
        } else {
            handler.postDelayed(collapse, if (state == DETAILS) DETAILS_MS else CARD_MS)
        }
    }

    private fun layoutParams(state: Float) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        // Room for the overshoot of the spring.
        dp(TOP + (if (state == DETAILS) DETAILS_HEIGHT else CARD_HEIGHT) + 16f).toInt(),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    }

    private fun dp(value: Float) = value * context.resources.displayMetrics.density

    private inner class IslandView : View(context) {
        var content: Content? = null
            set(value) {
                field = value
                contentDescription = value?.let { "${it.caption}, ${it.title}, ${it.level}%" }
                invalidate()
            }
        var target = COLLAPSED
            private set

        private val state = FloatValueHolder(COLLAPSED)
        private val spring = SpringAnimation(state).setMinimumVisibleChange(0.002f).apply {
            addUpdateListener { _, _, _ -> invalidate() }
        }
        private val font = ResourcesCompat.getFont(context, R.font.sf_pro)
        private val shape = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val bounds = RectF()
        private val clip = Path()
        private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (target == DETAILS) {
                    onOpen()
                    this@DynamicIsland.animateTo(COLLAPSED)
                } else {
                    this@DynamicIsland.animateTo(DETAILS)
                }
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                this@DynamicIsland.animateTo(if (velocityY < 0) COLLAPSED else DETAILS)
                return true
            }
        })

        fun animateTo(state: Float) {
            target = state
            spring.spring = SpringForce(state)
                .setStiffness(320f)
                .setDampingRatio(if (state == COLLAPSED) SpringForce.DAMPING_RATIO_NO_BOUNCY else 0.72f)
            spring.start()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent) = gestures.onTouchEvent(event)

        override fun onDraw(canvas: Canvas) {
            val content = content ?: return
            val card = state.value.coerceAtMost(if (target == CARD) 1.03f else CARD)
            val details = (state.value - CARD).coerceAtLeast(0f).takeIf { target == DETAILS || it > 0.08f } ?: 0f
            val halfWidth = lerp(dp(PILL_WIDTH), width - 2 * dp(MARGIN), card) / 2
            val height = lerp(dp(PILL_HEIGHT), dp(CARD_HEIGHT), card) + (dp(DETAILS_HEIGHT) - dp(CARD_HEIGHT)) * details
            bounds.set(width / 2f - halfWidth, dp(TOP), width / 2f + halfWidth, dp(TOP) + height)
            val radius = minOf(bounds.height() / 2, dp(CARD_HEIGHT) / 2)
            canvas.drawRoundRect(bounds, radius, radius, shape)

            clip.rewind()
            clip.addRoundRect(bounds, radius, radius, Path.Direction.CW)
            canvas.clipPath(clip)
            drawCard(canvas, content, alpha(card, 0.45f), 1 - alpha(details, 0.1f))
            if (details > 0) drawDetails(canvas, content.levels, alpha(details, 0.35f))
        }

        private fun drawCard(canvas: Canvas, content: Content, alpha: Float, ringAlpha: Float) {
            val centerY = bounds.top + minOf(bounds.height(), dp(CARD_HEIGHT)) / 2
            val image = dp(if (content.tinted) 38f else 56f)
            val imageX = bounds.left + dp(46f)
            drawImage(canvas, content.image, imageX, centerY, image, alpha, content.tinted)

            val ringX = bounds.right - dp(44f)
            drawRing(canvas, ringX, centerY, dp(23f), content.level, alpha * ringAlpha)
            drawText(canvas, "${content.level}", ringX, centerY + dp(5.5f), 16f, color(content.level), alpha * ringAlpha, Paint.Align.CENTER, bold = true)

            val textX = bounds.left + dp(86f)
            val space = ringX - dp(32f) - textX
            drawText(canvas, content.caption, textX, centerY - dp(7f), 14f, GRAY, alpha, Paint.Align.LEFT, maxWidth = space)
            drawText(canvas, content.title, textX, centerY + dp(15f), 20f, Color.WHITE, alpha, Paint.Align.LEFT, bold = true, maxWidth = space)
        }

        private fun drawDetails(canvas: Canvas, levels: List<Level>, alpha: Float) {
            val column = bounds.width() / levels.size
            val centerY = dp(TOP + CARD_HEIGHT + 34f)
            levels.forEachIndexed { index, level ->
                val x = bounds.left + column * (index + 0.5f)
                drawRing(canvas, x, centerY, dp(29f), level.percent, alpha)
                drawImage(canvas, level.image, x, centerY, dp(34f), alpha, false)
                drawText(canvas, "${level.percent}%" + if (level.charging) CHARGING else "", x, centerY + dp(50f), 16f, Color.WHITE, alpha, Paint.Align.CENTER, bold = true)
                drawText(canvas, level.label, x, centerY + dp(67f), 13f, GRAY, alpha, Paint.Align.CENTER)
            }
        }

        private fun drawImage(canvas: Canvas, res: Int, x: Float, y: Float, size: Float, alpha: Float, tinted: Boolean) {
            val drawable = image(res)
            val scale = size / maxOf(drawable.intrinsicWidth, drawable.intrinsicHeight)
            val halfWidth = drawable.intrinsicWidth * scale / 2
            val halfHeight = drawable.intrinsicHeight * scale / 2
            drawable.setTintList(if (tinted) ColorStateList.valueOf(Color.WHITE) else null)
            drawable.alpha = (alpha * 255).toInt()
            drawable.setBounds((x - halfWidth).toInt(), (y - halfHeight).toInt(), (x + halfWidth).toInt(), (y + halfHeight).toInt())
            drawable.draw(canvas)
        }

        private fun drawRing(canvas: Canvas, x: Float, y: Float, radius: Float, percent: Int, alpha: Float) {
            ring.strokeWidth = dp(5f)
            ring.color = color(percent)
            ring.alpha = (alpha * 70).toInt()
            canvas.drawCircle(x, y, radius, ring)
            ring.alpha = (alpha * 255).toInt()
            canvas.drawArc(x - radius, y - radius, x + radius, y + radius, -90f, percent * 3.6f, false, ring)
        }

        private fun drawText(
            canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: Int, alpha: Float,
            align: Paint.Align, bold: Boolean = false, maxWidth: Float = Float.MAX_VALUE
        ) {
            text.typeface = Typeface.create(font, if (bold) 600 else 400, false)
            text.textSize = dp(size)
            text.textAlign = align
            text.color = color
            text.alpha = (alpha * 255).toInt()
            val shown = if (maxWidth == Float.MAX_VALUE) value else TextUtils.ellipsize(value, text, maxWidth, TextUtils.TruncateAt.END).toString()
            canvas.drawText(shown, x, y, text)
        }

        private val images = HashMap<Int, Drawable>()
        private fun image(res: Int) = images.getOrPut(res) { ContextCompat.getDrawable(context, res)!!.mutate() }
    }

    companion object {
        private const val COLLAPSED = 0f
        private const val CARD = 1f
        private const val DETAILS = 2f
        private const val CARD_MS = 4_500L
        private const val DETAILS_MS = 7_000L
        private const val REMOVE_DELAY_MS = 1_400L

        // All in dp. The pill has the size of the system's own capsule around the camera.
        private const val TOP = 9f
        private const val MARGIN = 10f
        private const val PILL_WIDTH = 106f
        private const val PILL_HEIGHT = 30f
        private const val CARD_HEIGHT = 84f
        private const val DETAILS_HEIGHT = 196f

        private const val GREEN = 0xFF30D158.toInt()
        private const val RED = 0xFFFF453A.toInt()
        private const val GRAY = 0xFF98989F.toInt()
        private const val LOW_LEVEL = 20
        const val CHARGING = " \u26A1\uFE0E" // plain glyph instead of the yellow emoji

        fun color(percent: Int) = if (percent <= LOW_LEVEL) RED else GREEN

        private fun lerp(from: Float, to: Float, fraction: Float) = from + (to - from) * fraction

        /** Fades in over the last part of an animation, from [start] on. */
        private fun alpha(fraction: Float, start: Float) = ((fraction - start) / (1 - start)).coerceIn(0f, 1f)
    }
}
