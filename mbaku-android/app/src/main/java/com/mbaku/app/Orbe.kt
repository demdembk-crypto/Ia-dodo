package com.mbaku.app

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Le décor vivant de Mbaku : un ciel de nuit, une aurore violette et, au centre,
 * une orbe d'or entourée d'anneaux en gyroscope et de particules en orbite.
 * Elle respire en veille, vibre avec ta voix, tourbillonne quand elle réfléchit
 * et envoie des ondes quand elle parle. Un arc d'or montre la séance de concentration.
 */
class Orbe(context: Context) : View(context) {

    private val dp = resources.displayMetrics.density
    private val debut = System.nanoTime()
    private var niveauLisse = 0f
    private var energie = 0.3f
    private var vitesseRotation = 0.2f
    private var angle = 0f
    private var dernierTemps = 0L

    private class Etoile(val x: Float, val y: Float, val r: Float, val phase: Float, val vitesse: Float)
    private class Particule(val rayon: Float, val angle0: Float, val vitesse: Float, val taille: Float, val incl: Float)

    private val etoiles = List(110) { Etoile(Random.nextFloat(), Random.nextFloat(), Random.nextFloat() * 1.4f + 0.3f, Random.nextFloat() * 6.28f, Random.nextFloat() * 1.5f + 0.4f) }
    private val particules = List(70) { Particule(1.25f + Random.nextFloat() * 0.85f, Random.nextFloat() * 6.28f, (0.15f + Random.nextFloat() * 0.5f) * (if (Random.nextBoolean()) 1 else -1), Random.nextFloat() * 2.2f + 0.8f, Random.nextFloat() * 0.6f + 0.2f) }

    private val pFond = Paint()
    private val pAurore = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pEtoile = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val pHalo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pCoeur = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pAnneau = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pOnde = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pParticule = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pArc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val pFlou = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val ovale = RectF()

    private val OR = Color.rgb(242, 196, 109)
    private val OR_CLAIR = Color.rgb(255, 236, 190)
    private val VIOLET = Color.rgb(124, 92, 255)
    private val ROUGE = Color.rgb(255, 99, 99)

    /** Hauteur (0..1) du centre de l'orbe dans l'écran. */
    var centreY = 0.36f
    /** Rayon du cœur de l'orbe, en part de la largeur : réglé par l'écran pour qu'elle ne touche aucun texte. */
    var taille = 0.17f

    init { setLayerType(LAYER_TYPE_HARDWARE, null) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        pFond.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.rgb(12, 8, 26), Color.rgb(7, 6, 13), Color.rgb(4, 3, 8)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        pFlou.maskFilter = BlurMaskFilter(6 * dp, BlurMaskFilter.Blur.NORMAL)
    }

    override fun onDraw(c: Canvas) {
        val maintenant = System.nanoTime()
        val dt = if (dernierTemps == 0L) 0.016f else min(0.05f, (maintenant - dernierTemps) / 1e9f)
        dernierTemps = maintenant
        val t = (maintenant - debut) / 1e9f
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2f; val cy = h * centreY
        val base = min(w, h) * taille

        val phase = Etat.phase
        // Énergie et vitesse visées selon ce que fait Mbaku, atteintes en douceur.
        val (eVisee, vVisee) = when (phase) {
            Phase.VEILLE, Phase.PREPARATION -> 0.3f to 0.18f
            Phase.REPOS -> 0.18f to 0.08f
            Phase.ECOUTE -> 0.75f to 0.4f
            Phase.REFLEXION -> 0.6f to 1.6f
            Phase.RECHERCHE -> 0.7f to 2.2f
            Phase.PAROLE -> 0.85f to 0.55f
            Phase.ERREUR -> 0.2f to 0.1f
        }
        energie += (eVisee - energie) * min(1f, dt * 3f)
        vitesseRotation += (vVisee - vitesseRotation) * min(1f, dt * 2f)
        niveauLisse += (Etat.niveau - niveauLisse) * min(1f, dt * 12f)
        angle += vitesseRotation * dt

        val teinte = if (phase == Phase.ERREUR) ROUGE else OR

        // Ciel.
        c.drawRect(0f, 0f, w, h, pFond)
        // Aurore violette derrière l'orbe.
        val rA = base * (3.4f + 0.25f * sin(t * 0.5f))
        pAurore.shader = RadialGradient(cx, cy, rA, intArrayOf(alpha(VIOLET, 0.30f + 0.15f * energie), alpha(VIOLET, 0.08f), Color.TRANSPARENT), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, rA, pAurore)
        // Étoiles qui scintillent.
        for (e in etoiles) {
            val a = 0.25f + 0.55f * (0.5f + 0.5f * sin(t * e.vitesse + e.phase))
            pEtoile.alpha = (a * 255).toInt()
            c.drawCircle(e.x * w, e.y * h, e.r * dp * 0.6f, pEtoile)
        }

        // Rayon de l'orbe : respiration + voix.
        val souffle = sin(t * (if (phase == Phase.PAROLE) 5.5f else 1.4f)) * (0.03f + 0.04f * energie)
        val r = base * (1f + souffle + niveauLisse * 0.28f)

        // Ondes quand Mbaku parle, ou quand tu parles fort.
        if (phase == Phase.PAROLE || niveauLisse > 0.15f) {
            for (i in 0 until 3) {
                val k = ((t * 0.6f + i / 3f) % 1f)
                pOnde.color = alpha(teinte, (1f - k) * 0.45f)
                pOnde.strokeWidth = 1.6f * dp * (1f - k) + 0.4f * dp
                c.drawCircle(cx, cy, r * (1.1f + k * 1.4f), pOnde)
            }
        }

        // Halo doré.
        val rH = r * 2.1f
        pHalo.shader = RadialGradient(cx, cy, rH, intArrayOf(alpha(teinte, 0.55f * energie + 0.15f), alpha(teinte, 0.10f), Color.TRANSPARENT), floatArrayOf(0.3f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, rH, pHalo)

        // Anneaux en gyroscope (effet 3D : ellipses inclinées qui tournent).
        for (i in 0 until 3) {
            val inclinaison = 0.22f + 0.18f * i
            val rot = Math.toDegrees((angle * (1f + i * 0.35f) + i * 2.1f).toDouble()).toFloat()
            val rr = r * (1.35f + i * 0.2f)
            c.save()
            c.rotate(rot, cx, cy)
            ovale.set(cx - rr, cy - rr * inclinaison, cx + rr, cy + rr * inclinaison)
            pAnneau.strokeWidth = (1.2f + 0.4f * (2 - i)) * dp
            pAnneau.color = alpha(if (i == 1) VIOLET else teinte, 0.35f + 0.35f * energie)
            c.drawOval(ovale, pAnneau)
            c.restore()
        }

        // Particules en orbite (devant / derrière selon leur position, pour la profondeur).
        for (p in particules) {
            val a = p.angle0 + angle * p.vitesse * 3f
            val px = cx + cos(a) * r * p.rayon
            val py = cy + sin(a) * r * p.rayon * p.incl
            val devant = sin(a) > 0
            pParticule.color = alpha(if (p.vitesse > 0) teinte else OR_CLAIR, (if (devant) 0.85f else 0.35f) * (0.4f + 0.6f * energie))
            c.drawCircle(px, py, p.taille * dp * (if (devant) 1f else 0.7f), pParticule)
        }

        // Cœur de l'orbe : or clair au centre, or, puis bord violet.
        pCoeur.shader = RadialGradient(cx - r * 0.25f, cy - r * 0.3f, r * 1.25f,
            intArrayOf(Color.WHITE, OR_CLAIR, teinte, mix(teinte, VIOLET, 0.65f), alpha(VIOLET, 0.0f)),
            floatArrayOf(0f, 0.18f, 0.5f, 0.86f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, pCoeur)

        // Arcs qui tourbillonnent quand Mbaku réfléchit ou cherche.
        if (phase == Phase.REFLEXION || phase == Phase.RECHERCHE) {
            val rr = r * 1.18f
            ovale.set(cx - rr, cy - rr, cx + rr, cy + rr)
            pArc.strokeWidth = 2.5f * dp
            for (i in 0 until 3) {
                pArc.color = alpha(if (phase == Phase.RECHERCHE) VIOLET else OR_CLAIR, 0.8f)
                c.drawArc(ovale, Math.toDegrees(angle * 2.0).toFloat() + i * 120f, 50f, false, pArc)
            }
        }

        // Séance de concentration : piste + arc d'or lumineux.
        if (Concentration.active) {
            val rr = r * 1.95f
            ovale.set(cx - rr, cy - rr, cx + rr, cy + rr)
            pArc.strokeWidth = 3f * dp
            pArc.color = alpha(Color.WHITE, 0.10f)
            c.drawArc(ovale, -90f, 360f, false, pArc)
            val balayage = 360f * Concentration.progression
            pFlou.strokeWidth = 6f * dp
            pFlou.color = alpha(OR, 0.6f)
            c.drawArc(ovale, -90f, balayage, false, pFlou)
            pArc.color = OR_CLAIR
            c.drawArc(ovale, -90f, balayage, false, pArc)
        }

        postInvalidateOnAnimation()
    }

    /** L'orbe est-elle touchée ? */
    fun touche(x: Float, y: Float): Boolean {
        val cx = width / 2f; val cy = height * centreY
        val r = min(width, height) * taille * 2.2f
        val dx = x - cx; val dy = y - cy
        return dx * dx + dy * dy <= r * r
    }

    private fun alpha(c: Int, a: Float) = Color.argb((max(0f, min(1f, a)) * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))
    private fun mix(a: Int, b: Int, k: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt())

    @Suppress("unused") private val tau = (2 * PI).toFloat()
}
