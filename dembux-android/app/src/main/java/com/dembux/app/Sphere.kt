package com.dembux.app

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Sphère lumineuse façon Jarvis qui montre ce que fait Griot :
 *  - REPOS     : elle respire doucement
 *  - ECOUTE    : elle grossit et vibre avec ta voix
 *  - REFLEXION : des arcs tournent autour
 *  - PAROLE    : des ondes partent du centre pendant qu'il parle
 * Toucher la sphère = parler (comme l'ancien bouton micro).
 */
class Sphere(context: Context) : View(context) {

    enum class Etat { REPOS, ECOUTE, REFLEXION, PAROLE, DORT }

    var etat: Etat = Etat.REPOS
        set(v) { field = v; if (v != Etat.ECOUTE) niveauCible = 0f; invalidate() }

    private var niveauCible = 0f
    private var niveau = 0f
    private val debut = System.nanoTime()

    // Couleurs par état : turquoise au repos, bleu vif quand il écoute, violet quand il réfléchit,
    // vert quand il parle, gris quand il dort.
    private val turquoise = Color.rgb(94, 234, 212)
    private val bleuVif = Color.rgb(90, 190, 255)
    private val violet = Color.rgb(167, 139, 250)
    private val vert = Color.rgb(54, 211, 153)
    private val gris = Color.rgb(120, 130, 160)

    private val pHalo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pCoeur = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pAnneau = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pArc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val rect = RectF()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null) // nécessaire pour le flou du halo
        contentDescription = "Parler à Griot"
        isClickable = true
    }

    /** Volume du micro (rmsdB d'Android, environ -2 à 10). */
    fun niveauVoix(rmsdB: Float) {
        niveauCible = (rmsdB.coerceIn(0f, 10f) / 10f)
    }

    private fun couleur(): Int = when (etat) {
        Etat.REPOS -> turquoise
        Etat.ECOUTE -> bleuVif
        Etat.REFLEXION -> violet
        Etat.PAROLE -> vert
        Etat.DORT -> gris
    }

    private fun sombre(c: Int) = Color.rgb(Color.red(c) * 30 / 100, Color.green(c) * 30 / 100, Color.blue(c) * 30 / 100)

    private fun alpha(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = (System.nanoTime() - debut) / 1_000_000_000f
        val cx = width / 2f
        val cy = height / 2f
        val rMax = min(width, height) / 2f
        val base = rMax * 0.42f
        val c = couleur()

        niveau += (niveauCible - niveau) * 0.25f

        val pulsation = when (etat) {
            Etat.REPOS -> 1f + 0.04f * sin(t * 2f * PI.toFloat() / 3.5f)
            Etat.DORT -> 1f + 0.02f * sin(t * 2f * PI.toFloat() / 6f)
            Etat.ECOUTE -> 1.06f + 0.22f * niveau + 0.02f * sin(t * 12f)
            Etat.REFLEXION -> 1f + 0.03f * sin(t * 4f)
            Etat.PAROLE -> 1.04f + 0.06f * sin(t * 9f) * sin(t * 2.3f)
        }
        val r = base * pulsation

        // Halo flou
        pHalo.shader = null
        pHalo.color = alpha(c, when (etat) { Etat.DORT -> 40; Etat.REPOS -> 70; else -> 110 })
        pHalo.maskFilter = BlurMaskFilter(r * 0.6f, BlurMaskFilter.Blur.NORMAL)
        canvas.drawCircle(cx, cy, r * 1.15f, pHalo)

        // Anneaux fixes façon Jarvis autour de la sphère
        pAnneau.strokeWidth = max(1.5f, rMax * 0.006f)
        pAnneau.color = alpha(c, 45)
        canvas.drawCircle(cx, cy, rMax * 0.93f, pAnneau)
        pAnneau.color = alpha(c, 80)
        pAnneau.pathEffect = android.graphics.DashPathEffect(floatArrayOf(rMax * 0.03f, rMax * 0.025f), t * rMax * 0.05f)
        canvas.drawCircle(cx, cy, rMax * 0.78f, pAnneau)
        pAnneau.pathEffect = null

        // Ondes (parole) ou échos (écoute)
        if (etat == Etat.PAROLE || etat == Etat.ECOUTE) {
            pAnneau.strokeWidth = rMax * 0.02f
            for (i in 0 until 3) {
                val p = ((t * (if (etat == Etat.PAROLE) 0.7f else 1.2f)) + i / 3f) % 1f
                val rr = r * (1f + p * 0.9f)
                if (rr > rMax * 0.98f) continue
                pAnneau.color = alpha(c, ((1f - p) * 160).toInt())
                canvas.drawCircle(cx, cy, rr, pAnneau)
            }
        }

        // Arcs qui tournent (réflexion)
        if (etat == Etat.REFLEXION) {
            pArc.strokeWidth = rMax * 0.035f
            for (i in 0 until 3) {
                val rr = r * (1.2f + i * 0.17f)
                rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
                val angle = (t * (120f + i * 70f) * (if (i % 2 == 0) 1 else -1)) % 360f
                pArc.color = alpha(c, 200 - i * 50)
                canvas.drawArc(rect, angle, 70f + i * 25f, false, pArc)
            }
        }

        // Cœur de la sphère : dégradé lumineux
        pCoeur.shader = RadialGradient(
            cx - r * 0.3f, cy - r * 0.35f, r * 1.4f,
            intArrayOf(if (etat == Etat.DORT) Color.LTGRAY else Color.WHITE, c, alpha(sombre(c), 235), alpha(sombre(c), 70)),
            floatArrayOf(0f, 0.28f, 0.75f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, pCoeur)

        // Fine bordure brillante
        pAnneau.strokeWidth = max(2f, rMax * 0.012f)
        pAnneau.color = alpha(Color.WHITE, 120)
        canvas.drawCircle(cx, cy, r, pAnneau)

        postInvalidateOnAnimation()
    }
}
