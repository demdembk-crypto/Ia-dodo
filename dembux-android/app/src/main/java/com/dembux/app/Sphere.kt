package com.dembux.app

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Sphère d'énergie « dansante » qui montre ce que fait Griot :
 * des lumières de couleur tournoient à l'intérieur et le bord ondule.
 *  - REPOS     : elle danse doucement
 *  - ECOUTE    : elle grossit et ondule avec ta voix
 *  - REFLEXION : les lumières accélèrent, des arcs tournent autour
 *  - PAROLE    : elle danse en rythme, des ondes partent du centre
 *  - DORT      : grise, presque immobile
 * Toucher la sphère = parler.
 */
class Sphere(context: Context) : View(context) {

    enum class Etat { REPOS, ECOUTE, REFLEXION, PAROLE, DORT }

    var etat: Etat = Etat.REPOS
        set(v) { field = v; if (v != Etat.ECOUTE) niveauCible = 0f; invalidate() }

    private var niveauCible = 0f
    private var niveau = 0f
    private val debut = System.nanoTime()

    private val cyan = Color.rgb(57, 198, 255)
    private val bleuVif = Color.rgb(90, 190, 255)
    private val violet = Color.rgb(167, 139, 250)
    private val vert = Color.rgb(54, 211, 153)
    private val rose = Color.rgb(244, 114, 182)
    private val turquoise = Color.rgb(34, 238, 220)
    private val gris = Color.rgb(120, 130, 160)

    private val pHalo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pFond = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pTache = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val pReflet = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pAnneau = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pBord = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val pArc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val rect = RectF()
    private val forme = Path()
    private val ruban = Path()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null) // nécessaire pour le flou et le mélange des lumières
        contentDescription = "Parler à Griot"
        isClickable = true
    }

    /** Volume du micro (rmsdB d'Android, environ -2 à 10). */
    fun niveauVoix(rmsdB: Float) {
        niveauCible = (rmsdB.coerceIn(0f, 10f) / 10f)
    }

    private fun couleur(): Int = when (etat) {
        Etat.REPOS -> cyan
        Etat.ECOUTE -> bleuVif
        Etat.REFLEXION -> violet
        Etat.PAROLE -> vert
        Etat.DORT -> gris
    }

    private fun alpha(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))

    /** Contour qui ondule : rayon modulé par des vagues qui tournent. */
    private fun onduler(p: Path, cx: Float, cy: Float, r: Float, amp: Float, t: Float, phase: Float) {
        p.reset()
        val n = 90
        for (i in 0..n) {
            val a = (i.toFloat() / n) * 2f * PI.toFloat()
            val v = sin(3f * a + t * 1.7f + phase) * 0.55f + sin(5f * a - t * 2.3f + phase * 2f) * 0.3f + sin(2f * a + t * 0.9f) * 0.15f
            val rr = r * (1f + amp * v)
            val x = cx + rr * cos(a); val y = cy + rr * sin(a)
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = (System.nanoTime() - debut) / 1_000_000_000f
        val cx = width / 2f
        val cy = height / 2f
        val rMax = min(width, height) / 2f
        val base = rMax * 0.5f
        val c = couleur()
        niveau += (niveauCible - niveau) * 0.25f

        // Vitesse de la danse et force des vagues selon l'état
        val vitesse = when (etat) { Etat.DORT -> 0.25f; Etat.REPOS -> 0.8f; Etat.ECOUTE -> 1.4f; Etat.REFLEXION -> 2.2f; Etat.PAROLE -> 1.8f }
        val amp = when (etat) {
            Etat.DORT -> 0.01f
            Etat.REPOS -> 0.035f
            Etat.ECOUTE -> 0.05f + 0.16f * niveau
            Etat.REFLEXION -> 0.045f
            Etat.PAROLE -> 0.06f + 0.05f * (0.5f + 0.5f * sin(t * 9f))
        }
        val pulsation = when (etat) {
            Etat.REPOS -> 1f + 0.03f * sin(t * 2f * PI.toFloat() / 3.5f)
            Etat.DORT -> 1f
            Etat.ECOUTE -> 1.05f + 0.15f * niveau
            Etat.REFLEXION -> 1f + 0.02f * sin(t * 4f)
            Etat.PAROLE -> 1.03f + 0.05f * sin(t * 9f) * sin(t * 2.3f)
        }
        val r = base * pulsation
        val td = t * vitesse

        // Halo flou
        pHalo.color = alpha(c, if (etat == Etat.DORT) 40 else 120)
        pHalo.maskFilter = BlurMaskFilter(r * 0.55f, BlurMaskFilter.Blur.NORMAL)
        canvas.drawCircle(cx, cy, r * 1.12f, pHalo)

        // Anneaux fixes autour
        pAnneau.strokeWidth = max(1.5f, rMax * 0.006f)
        pAnneau.color = alpha(c, 50)
        canvas.drawCircle(cx, cy, rMax * 0.95f, pAnneau)
        pAnneau.color = alpha(c, 90)
        pAnneau.pathEffect = android.graphics.DashPathEffect(floatArrayOf(rMax * 0.012f, rMax * 0.03f), t * rMax * 0.04f)
        canvas.drawCircle(cx, cy, rMax * 0.86f, pAnneau)
        pAnneau.pathEffect = null

        // Ondes (parole) ou échos (écoute)
        if (etat == Etat.PAROLE || etat == Etat.ECOUTE) {
            pAnneau.strokeWidth = rMax * 0.015f
            for (i in 0 until 3) {
                val p = ((t * (if (etat == Etat.PAROLE) 0.7f else 1.2f)) + i / 3f) % 1f
                val rr = r * (1.08f + p * 0.65f)
                if (rr > rMax * 0.98f) continue
                pAnneau.color = alpha(c, ((1f - p) * 150).toInt())
                canvas.drawCircle(cx, cy, rr, pAnneau)
            }
        }

        // Arcs qui tournent (réflexion)
        if (etat == Etat.REFLEXION) {
            pArc.strokeWidth = rMax * 0.03f
            for (i in 0 until 3) {
                val rr = r * (1.18f + i * 0.13f)
                rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
                val angle = (t * (120f + i * 70f) * (if (i % 2 == 0) 1 else -1)) % 360f
                pArc.color = alpha(c, 200 - i * 50)
                canvas.drawArc(rect, angle, 70f + i * 25f, false, pArc)
            }
        }

        // Rubans de lumière qui dansent autour du bord
        if (etat != Etat.DORT) {
            for (k in 0 until 2) {
                onduler(ruban, cx, cy, r * (1.04f + k * 0.05f), amp * 1.8f + 0.02f, td * (1.1f + k * 0.4f), 1.7f + k * 2.1f)
                pBord.strokeWidth = rMax * (0.012f - k * 0.004f)
                pBord.color = alpha(if (k == 0) c else violet, 140 - k * 50)
                canvas.drawPath(ruban, pBord)
            }
        }

        // Corps de la sphère au contour ondulant
        onduler(forme, cx, cy, r, amp, td, 0f)
        pFond.shader = RadialGradient(cx, cy, r * 1.1f,
            intArrayOf(alpha(c, 90), Color.rgb(6, 30, 80), Color.rgb(2, 10, 30)),
            floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP)
        canvas.drawPath(forme, pFond)

        // Lumières qui tournoient à l'intérieur (mélange additif)
        val couleurs = if (etat == Etat.DORT) intArrayOf(gris, gris, gris, gris)
            else intArrayOf(c, violet, turquoise, if (etat == Etat.PAROLE) vert else rose)
        val sauve = canvas.save()
        canvas.clipPath(forme)
        for (i in couleurs.indices) {
            val ph = i * 1.57f
            val orbite = r * (0.32f + 0.12f * sin(td * 0.7f + ph))
            val x = cx + orbite * cos(td * (0.9f + i * 0.23f) + ph)
            val y = cy + orbite * sin(td * (1.1f + i * 0.17f) + ph * 1.3f)
            val rt = r * (0.62f + 0.12f * sin(td * 1.3f + ph) + 0.18f * niveau)
            pTache.shader = RadialGradient(x, y, rt,
                intArrayOf(alpha(couleurs[i], if (etat == Etat.DORT) 70 else 200), alpha(couleurs[i], 60), alpha(couleurs[i], 0)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, rt, pTache)
        }
        // Cœur blanc lumineux qui bat
        val rc = r * (0.28f + 0.06f * sin(td * 2f) + 0.12f * niveau)
        pTache.shader = RadialGradient(cx, cy, rc,
            intArrayOf(Color.argb(if (etat == Etat.DORT) 60 else 220, 255, 255, 255), Color.argb(0, 255, 255, 255)),
            null, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, rc, pTache)
        canvas.restoreToCount(sauve)

        // Reflet de verre en haut à gauche
        pReflet.shader = RadialGradient(cx - r * 0.32f, cy - r * 0.42f, r * 0.42f,
            Color.argb(110, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx - r * 0.32f, cy - r * 0.42f, r * 0.42f, pReflet)

        // Bord lumineux
        pBord.strokeWidth = max(2f, rMax * 0.012f)
        pBord.color = alpha(Color.WHITE, 150)
        canvas.drawPath(forme, pBord)

        postInvalidateOnAnimation()
    }
}
