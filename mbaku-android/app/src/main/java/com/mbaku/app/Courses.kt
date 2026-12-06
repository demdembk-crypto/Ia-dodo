package com.mbaku.app

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Page Courses : toutes les réunions et toutes les courses du jour (programme PMU, via Zaraki).
 * Touche une course pour voir les 5 chevaux de Zaraki, les outsiders et l'arrivée.
 */
class PageCourses(a: Activity, ui: Ui) : Page(a, ui) {
    private val zone = ui.colonne()
    private val vueCourse = VueCourse(a, ui)
    private val sousTitre = ui.texte("", 13f, Ui.GRIS)
    private val choixJour = ui.rangee()
    private var dernier = 0L
    private var demain = false
    /** Course ouverte (réunion, course), ou null quand on voit la liste. */
    private var ouverte: Pair<Int, Int>? = null
    private var programme: JSONObject? = null

    init {
        enTete("TOUTES LES COURSES", "Réunions du jour")
        contenu.addView(sousTitre)
        contenu.addView(choixJour.apply { setPadding(0, ui.px(10), 0, ui.px(4)) })
        contenu.addView(zone)
        contenu.addView(astuce("À dire : « Mbaku, tes 5 chevaux pour la R1C4 », « qui est favori dans la R2C3 ? », « l'arrivée de la R1C1 »"))
        majChoixJour()
    }

    /** Bouton retour du téléphone : revient de la course à la liste. Renvoie true si c'est géré. */
    fun retour(): Boolean {
        if (ouverte == null) return false
        ouverte = null
        afficherListe()
        return true
    }

    private fun majChoixJour() {
        choixJour.removeAllViews()
        for ((libelle, d) in listOf("Aujourd'hui" to false, "Demain" to true)) {
            val actif = d == demain
            choixJour.addView(ui.puce(libelle, if (actif) Ui.OR_CLAIR else Ui.GRIS, if (actif) 0x44F2C46D else 0x14FFFFFF).apply {
                setPadding(ui.px(16), ui.px(9), ui.px(16), ui.px(9))
                setOnClickListener {
                    if (demain == d) return@setOnClickListener
                    demain = d; ouverte = null; dernier = 0; majChoixJour(); rafraichir()
                }
            })
        }
    }

    private fun dateVoulue(): String {
        val c = Calendar.getInstance()
        if (demain) c.add(Calendar.DAY_OF_YEAR, 1)
        return SimpleDateFormat("ddMMyyyy", Locale.FRANCE).format(c.time)
    }

    override fun rafraichir() {
        if (ouverte != null) return
        if (programme != null && System.currentTimeMillis() - dernier < 3 * 60_000) return
        dernier = System.currentTimeMillis()
        zone.removeAllViews()
        zone.addView(ui.texte("Je récupère le programme…", 15f, Ui.GRIS).apply { setPadding(0, ui.px(20), 0, ui.px(20)) })
        enArrierePlan({ Cerveau.page(a, "/programme?date=" + dateVoulue()) }) { j ->
            if (j == null || j.optJSONArray("reunions") == null) {
                programme = null; dernier = 0
                zone.removeAllViews()
                zone.addView(ui.texte(j?.optString("erreur")?.ifBlank { null } ?: "Je n'arrive pas à avoir le programme. Vérifie internet puis touche Actualiser.", 15f, Ui.ROUGE))
                zone.addView(ui.bouton("Actualiser", principal = false) { dernier = 0; rafraichir() })
                return@enArrierePlan
            }
            programme = j
            if (ouverte == null) afficherListe()
        }
    }

    private fun afficherListe() {
        (vue as ScrollView).scrollTo(0, 0)
        zone.removeAllViews()
        val j = programme ?: run { rafraichir(); return }
        val reunions = j.optJSONArray("reunions") ?: JSONArray()
        var total = 0
        for (i in 0 until reunions.length()) total += reunions.getJSONObject(i).optJSONArray("courses")?.length() ?: 0
        sousTitre.text = if (reunions.length() == 0) "" else "${reunions.length()} réunion${if (reunions.length() > 1) "s" else ""} · $total courses"
        if (reunions.length() == 0) {
            zone.addView(ui.texte("Pas de courses PMU ${if (demain) "demain" else "aujourd'hui"}.", 16f, Ui.GRIS)); return
        }
        val maintenant = SimpleDateFormat("HH:mm", Locale.FRANCE).format(java.util.Date())
        for (i in 0 until reunions.length()) {
            val re = reunions.getJSONObject(i)
            val pays = re.optString("pays").let { if (it.isBlank() || it.equals("FRA", true) || it.equals("FR", true) || it.equals("France", true)) "" else "  ·  $it" }
            zone.addView(ui.titre("R${re.optInt("r")}  ·  ${re.optString("hippodrome").uppercase()}$pays"))
            val courses = re.optJSONArray("courses") ?: JSONArray()
            for (k in 0 until courses.length()) zone.addView(ligneCourse(courses.getJSONObject(k), maintenant))
        }
        zone.addView(ui.bouton("Actualiser", principal = false) { dernier = 0; programme = null; rafraichir() }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(16) }
        })
    }

    private fun ligneCourse(co: JSONObject, maintenant: String): View {
        val carte = ui.carte()
        val l = ui.ligne()
        val heure = co.optString("heure")
        val arrivee = co.optJSONArray("arrivee")
        val finie = arrivee != null && arrivee.length() > 0
        val passee = !demain && heure.isNotBlank() && heure < maintenant
        l.addView(ui.pastille("C${co.optInt("c")}", if (co.optBoolean("quinte")) Ui.OR else 0x33F2C46D,
            if (co.optBoolean("quinte")) android.graphics.Color.rgb(24, 16, 36) else Ui.OR_CLAIR, 48))
        val info = ui.colonne().apply { setPadding(ui.px(12), 0, 0, 0); layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        info.addView(ui.texte(co.optString("nom").ifBlank { "Course ${co.optInt("c")}" }.lowercase().replaceFirstChar { it.uppercase() }, 15f, Ui.BLANC, gras = true))
        val details = listOf(
            discipline(co.optString("discipline")),
            co.optInt("distance").takeIf { it > 0 }?.let { "$it m" } ?: "",
            co.optInt("partants").takeIf { it > 0 }?.let { "$it partants" } ?: "",
        ).filter { it.isNotBlank() }.joinToString("  ·  ")
        if (details.isNotBlank()) info.addView(ui.texte(details, 12f, Ui.GRIS))
        if (finie) info.addView(ui.texte("Arrivée : " + (0 until minOf(5, arrivee!!.length())).joinToString(" – ") { arrivee.opt(it).toString() }, 13f, Ui.OR_CLAIR, gras = true))
        if (co.optBoolean("quinte")) info.addView(ui.texte("Quinté du jour", 12f, Ui.OR, gras = true))
        l.addView(info)
        l.addView(ui.texte(heure, 16f, if (passee || finie) Ui.GRIS else Ui.OR, gras = true).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2); gravity = Gravity.END
        })
        carte.addView(l)
        carte.alpha = if (passee && !finie) 0.75f else 1f
        carte.isClickable = true
        carte.setOnClickListener { ouvrir(co) }
        return carte
    }

    private fun ouvrir(co: JSONObject) {
        val r = co.optInt("r"); val c = co.optInt("c")
        ouverte = r to c
        (vue as ScrollView).scrollTo(0, 0)
        zone.removeAllViews()
        zone.addView(ui.bouton("‹  Toutes les courses", principal = false) { retour() })
        val arrivee = co.optJSONArray("arrivee")
        if (arrivee != null && arrivee.length() > 0) {
            val carte = ui.carte()
            carte.addView(ui.texte("ARRIVÉE OFFICIELLE", 12f, Ui.OR, gras = true).apply { letterSpacing = 0.25f })
            carte.addView(ui.texte((0 until arrivee.length()).joinToString("  –  ") { arrivee.opt(it).toString() }, 20f, Ui.BLANC, gras = true).apply { setPadding(0, ui.px(6), 0, 0) })
            zone.addView(carte.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(12) } })
        }
        val attente = ui.texte("Zaraki analyse la R${r}C${c}…", 15f, Ui.GRIS).apply { setPadding(0, ui.px(20), 0, ui.px(20)) }
        zone.addView(attente)
        zone.addView(vueCourse.zone.also { (it.parent as? LinearLayout)?.removeView(it); it.removeAllViews() })
        enArrierePlan({ Cerveau.page(a, "/quinte?r=$r&c=$c") }) { j ->
            if (ouverte != (r to c)) return@enArrierePlan
            zone.removeView(attente)
            vueCourse.afficher(j)
        }
    }

    private fun discipline(d: String) = when (d.uppercase()) {
        "ATTELE" -> "Trot attelé"
        "MONTE" -> "Trot monté"
        "PLAT" -> "Plat"
        "HAIES" -> "Haies"
        "STEEPLECHASE" -> "Steeple"
        "CROSS" -> "Cross"
        else -> d.lowercase().replaceFirstChar { it.uppercase() }
    }
}
