package com.dembux.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Fond de panneau façon « Command Center » : coins coupés, dégradé bleu nuit,
 * bordure néon avec un halo, et petits traits lumineux aux coins.
 */
class Hud(
    private val densite: Float,
    private val couleur: Int = Color.rgb(56, 189, 248),
    private val fort: Boolean = false,
    private val coupe: Float = 14f,
) : Drawable() {

    private val pFond = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pBord = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pCoin = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val chemin = Path()

    private fun a(c: Int, al: Int) = Color.argb(al, Color.red(c), Color.green(c), Color.blue(c))

    override fun onBoundsChange(b: Rect) {
        val m = 3f * densite
        val l = b.left + m; val t = b.top + m; val r = b.right - m; val bo = b.bottom - m
        val k = minOf(coupe * densite, (r - l) / 4f, (bo - t) / 4f)
        chemin.reset()
        chemin.moveTo(l + k, t); chemin.lineTo(r, t); chemin.lineTo(r, bo - k)
        chemin.lineTo(r - k, bo); chemin.lineTo(l, bo); chemin.lineTo(l, t + k); chemin.close()
        pFond.shader = LinearGradient(0f, t, 0f, bo,
            if (fort) Color.rgb(12, 52, 110) else Color.rgb(9, 30, 64),
            if (fort) Color.rgb(6, 26, 60) else Color.rgb(3, 12, 30), Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawPath(chemin, pFond)
        pHalo.strokeWidth = 5f * densite; pHalo.color = a(couleur, if (fort) 70 else 40)
        canvas.drawPath(chemin, pHalo)
        pBord.strokeWidth = (if (fort) 1.8f else 1.2f) * densite; pBord.color = a(couleur, if (fort) 255 else 190)
        canvas.drawPath(chemin, pBord)
        // Traits lumineux aux coins
        val m = 3f * densite; val L = 18f * densite
        pCoin.strokeWidth = 2.6f * densite; pCoin.color = a(Color.WHITE, 200)
        canvas.drawLine(b.right - m - L, b.top + m, b.right - m, b.top + m, pCoin)
        canvas.drawLine(b.left + m, b.bottom - m, b.left + m + L, b.bottom - m, pCoin)
        pCoin.color = couleur
        canvas.drawLine(b.right - m, b.top + m, b.right - m, b.top + m + L, pCoin)
        canvas.drawLine(b.left + m, b.bottom - m - L, b.left + m, b.bottom - m, pCoin)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
