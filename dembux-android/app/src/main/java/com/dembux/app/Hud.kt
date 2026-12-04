package com.dembux.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Fond de panneau façon cockpit : coins bien arrondis, verre bleu lumineux,
 * bordure néon avec un halo, reflet brillant en haut (effet relief).
 * `coupe` règle l'arrondi des coins.
 */
class Hud(
    private val densite: Float,
    private val couleur: Int = Color.rgb(57, 198, 255),
    private val fort: Boolean = false,
    private val coupe: Float = 14f,
) : Drawable() {

    private val pFond = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pReflet = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pBord = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pLisere = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cadre = RectF()
    private val haut = RectF()
    private val cheminReflet = Path()
    private var rayon = 0f

    private fun a(c: Int, al: Int) = Color.argb(al.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))

    override fun onBoundsChange(b: Rect) {
        val m = 5f * densite
        cadre.set(b.left + m, b.top + m, b.right - m, b.bottom - m)
        rayon = minOf(coupe * 1.6f * densite, cadre.width() / 2f, cadre.height() / 2f)
        pFond.shader = LinearGradient(0f, cadre.top, 0f, cadre.bottom,
            intArrayOf(
                if (fort) Color.rgb(36, 112, 210) else Color.rgb(26, 84, 168),
                if (fort) Color.rgb(10, 46, 108) else Color.rgb(8, 36, 86),
                Color.rgb(2, 12, 34)
            ),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        // Reflet : le haut du panneau, plus clair, qui s'estompe vers le milieu.
        val h = cadre.height() * 0.42f
        haut.set(cadre.left + 2 * densite, cadre.top + 2 * densite, cadre.right - 2 * densite, cadre.top + h)
        cheminReflet.reset()
        cheminReflet.addRoundRect(haut, floatArrayOf(rayon, rayon, rayon, rayon, rayon * 2, rayon * 0.6f, rayon * 2, rayon * 0.6f), Path.Direction.CW)
        pReflet.shader = LinearGradient(0f, haut.top, 0f, haut.bottom,
            Color.argb(if (fort) 70 else 50, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        // Halo néon : plusieurs traits de plus en plus larges et transparents.
        for (i in 3 downTo 1) {
            pHalo.strokeWidth = i * 2.4f * densite
            pHalo.color = a(couleur, (if (fort) 42 else 30) / i * 2)
            canvas.drawRoundRect(cadre, rayon, rayon, pHalo)
        }
        canvas.drawRoundRect(cadre, rayon, rayon, pFond)
        canvas.drawPath(cheminReflet, pReflet)
        pBord.strokeWidth = (if (fort) 2.2f else 1.8f) * densite
        pBord.color = a(couleur, if (fort) 255 else 225)
        canvas.drawRoundRect(cadre, rayon, rayon, pBord)
        // Liseré blanc très fin sur le bord haut : donne le relief.
        pLisere.strokeWidth = 1f * densite
        pLisere.color = Color.argb(90, 255, 255, 255)
        canvas.drawLine(cadre.left + rayon, cadre.top + 1.5f * densite, cadre.right - rayon, cadre.top + 1.5f * densite, pLisere)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
