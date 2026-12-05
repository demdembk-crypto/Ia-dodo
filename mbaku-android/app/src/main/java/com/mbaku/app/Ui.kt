package com.mbaku.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** Petite boîte à outils de mise en forme : style « nuit et or » de Mbaku, partout pareil. */
class Ui(val c: Context) {
    val dp = c.resources.displayMetrics.density
    fun px(v: Int) = (v * dp).toInt()

    companion object {
        val OR = Color.rgb(242, 196, 109)
        val OR_CLAIR = Color.rgb(255, 236, 190)
        val VIOLET = Color.rgb(124, 92, 255)
        val GRIS = Color.rgb(150, 142, 175)
        val BLANC = Color.WHITE
        val VERT = Color.rgb(74, 222, 128)
        val ROUGE = Color.rgb(255, 120, 120)
    }

    fun texte(t: String, taille: Float, couleur: Int, gras: Boolean = false, police: String = "sans-serif-medium", centre: Boolean = false) =
        TextView(c).apply {
            text = t; textSize = taille; setTextColor(couleur)
            gravity = if (centre) Gravity.CENTER else Gravity.START
            typeface = Typeface.create(police, if (gras) Typeface.BOLD else Typeface.NORMAL)
            // Interligne aéré et un peu d'air sous chaque texte : les phrases ne se chevauchent jamais.
            setLineSpacing(px(3).toFloat(), 1.18f)
            includeFontPadding = true
            setPadding(0, 0, 0, px(3))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    /** Une rangée de puces qui passe à la ligne toute seule quand il n'y a plus de place. */
    fun rangee(): ViewGroup = Rangee(c, px(8))

    fun titre(t: String) = texte(t, 12f, OR, gras = true).apply { letterSpacing = 0.25f; setPadding(0, px(18), 0, px(8)) }

    fun colonne() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    fun ligne() = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    /** Effet verre : fond translucide + fin liseré. */
    fun verre(rayon: Float = 18f, fond: Int = 0x1CFFFFFF, bord: Int = 0x26FFFFFF) = GradientDrawable().apply {
        cornerRadius = rayon * dp; setColor(fond); setStroke(px(1).coerceAtLeast(1), bord)
    }

    fun carte(): LinearLayout = colonne().apply {
        background = verre()
        setPadding(px(16), px(14), px(16), px(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) }
    }

    fun bouton(t: String, principal: Boolean = true, action: () -> Unit) = texte(t, 15f, if (principal) Color.rgb(24, 16, 36) else OR_CLAIR, gras = true, centre = true).apply {
        setPadding(px(16), px(14), px(16), px(14))
        background = if (principal) GradientDrawable().apply { cornerRadius = 28 * dp; colors = intArrayOf(OR_CLAIR, OR); orientation = GradientDrawable.Orientation.TL_BR }
        else verre(28f, 0x14FFFFFF, 0x66F2C46D)
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6); bottomMargin = px(6) }
    }

    /** Pastille ronde avec un numéro (numéro de cheval). */
    fun pastille(t: String, fond: Int, couleur: Int, taille: Int = 42) = texte(t, 16f, couleur, gras = true, centre = true).apply {
        setPadding(0, 0, 0, 0); setLineSpacing(0f, 1f); maxLines = 1
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fond) }
        layoutParams = LinearLayout.LayoutParams(px(taille), px(taille))
    }

    /** Barre de score (0..100). */
    fun barre(valeur: Float, couleur: Int = OR): View = LinearLayout(c).apply {
        background = GradientDrawable().apply { cornerRadius = 4 * dp; setColor(0x22FFFFFF) }
        layoutParams = LinearLayout.LayoutParams(-1, px(6)).apply { topMargin = px(6) }
        addView(View(c).apply {
            background = GradientDrawable().apply { cornerRadius = 4 * dp; setColor(couleur) }
        }, LinearLayout.LayoutParams(0, -1, valeur.coerceIn(2f, 100f)))
        addView(View(c), LinearLayout.LayoutParams(0, -1, (100f - valeur).coerceIn(0f, 98f)))
    }

    fun puce(t: String, couleur: Int = OR_CLAIR, fond: Int = 0x22F2C46D) = texte(t, 12f, couleur, gras = true, centre = true).apply {
        setPadding(px(12), px(6), px(12), px(6))
        background = verre(14f, fond, 0x44F2C46D)
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        layoutParams = ViewGroup.MarginLayoutParams(-2, -2)
    }
}

/** Disposition « en flux » : les enfants se rangent de gauche à droite et passent à la ligne. */
class Rangee(c: Context, private val ecart: Int) : ViewGroup(c) {
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val largeur = MeasureSpec.getSize(wSpec)
        var x = 0; var y = 0; var hLigne = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            v.measure(MeasureSpec.makeMeasureSpec(largeur, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            if (x > 0 && x + v.measuredWidth > largeur) { x = 0; y += hLigne + ecart; hLigne = 0 }
            x += v.measuredWidth + ecart; hLigne = maxOf(hLigne, v.measuredHeight)
        }
        setMeasuredDimension(largeur, y + hLigne)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val largeur = r - l
        var x = 0; var y = 0; var hLigne = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (x > 0 && x + v.measuredWidth > largeur) { x = 0; y += hLigne + ecart; hLigne = 0 }
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
            x += v.measuredWidth + ecart; hLigne = maxOf(hLigne, v.measuredHeight)
        }
    }
    override fun generateDefaultLayoutParams() = MarginLayoutParams(-2, -2)
    override fun generateLayoutParams(p: LayoutParams?) = MarginLayoutParams(p)
    override fun checkLayoutParams(p: LayoutParams?) = p is MarginLayoutParams
}
