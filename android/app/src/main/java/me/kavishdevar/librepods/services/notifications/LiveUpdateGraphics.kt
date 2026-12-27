package me.kavishdevar.librepods.services.notifications

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.ContextCompat
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.createBitmap
import me.kavishdevar.librepods.presentation.overlays.DynamicIsland

/** Pictures for [LiveUpdateNotification]. Notifications have no view for rings, so they are drawn. */
class LiveUpdateGraphics(private val context: Context) {
    /** A battery ring around a picture. The dark disc keeps the white AirPods visible on light notifications. */
    fun ring(percent: Int, image: Int, dimmed: Boolean = false) = bitmap {
        drawDisc(this)
        drawRing(this, percent)
        drawImage(this, image, SIZE * 0.56f, if (dimmed) 90 else 255)
    }

    fun ringWithNumber(percent: Int) = bitmap {
        drawDisc(this)
        drawRing(this, percent)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = DynamicIsland.color(percent)
            textAlign = Paint.Align.CENTER
            textSize = SIZE * 0.34f
            typeface = Typeface.DEFAULT_BOLD
        }
        drawText("$percent", SIZE / 2f, SIZE / 2f + paint.textSize * 0.36f, paint)
    }

    fun icon(image: Int) = bitmap {
        drawDisc(this)
        drawImage(this, image, SIZE * 0.58f, 255)
    }

    /** The capsule is black already and cuts off the corners of its picture, which a ring does not reach. */
    fun capsule(percent: Int, image: Int) = bitmap {
        drawRing(this, percent)
        drawImage(this, image, SIZE * 0.62f, 255)
    }

    private fun bitmap(draw: Canvas.() -> Unit): Bitmap = createBitmap(SIZE, SIZE).applyCanvas(draw)

    private fun drawDisc(canvas: Canvas) {
        canvas.drawCircle(SIZE / 2f, SIZE / 2f, SIZE / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DISC })
    }

    private fun drawRing(canvas: Canvas, percent: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = SIZE * 0.09f
            strokeCap = Paint.Cap.ROUND
            color = DynamicIsland.color(percent)
            alpha = 70
        }
        val inset = SIZE * 0.06f
        val oval = RectF(inset, inset, SIZE - inset, SIZE - inset)
        canvas.drawOval(oval, paint)
        paint.alpha = 255
        canvas.drawArc(oval, -90f, percent * 3.6f, false, paint)
    }

    private fun drawImage(canvas: Canvas, image: Int, size: Float, alpha: Int) {
        val drawable = ContextCompat.getDrawable(context, image)!!.mutate()
        val scale = size / maxOf(drawable.intrinsicWidth, drawable.intrinsicHeight)
        val halfWidth = (drawable.intrinsicWidth * scale / 2).toInt()
        val halfHeight = (drawable.intrinsicHeight * scale / 2).toInt()
        drawable.alpha = alpha
        drawable.setBounds(SIZE / 2 - halfWidth, SIZE / 2 - halfHeight, SIZE / 2 + halfWidth, SIZE / 2 + halfHeight)
        drawable.draw(canvas)
    }

    private companion object {
        const val SIZE = 192
        val DISC = Color.rgb(20, 20, 22)
    }
}
