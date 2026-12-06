package com.mbaku.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Base commune : une page qui défile, avec un titre et un rappel de ce qu'on peut dire. */
abstract class Page(val a: Activity, val ui: Ui) {
    val contenu: LinearLayout = ui.colonne().apply { setPadding(ui.px(20), ui.px(64), ui.px(20), ui.px(190)) }
    val vue: View = ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(contenu) }
    abstract fun rafraichir()

    protected fun enTete(petit: String, grand: String) {
        contenu.addView(ui.texte(petit, 12f, Ui.OR, gras = true).apply { letterSpacing = 0.3f })
        contenu.addView(ui.texte(grand, 26f, Ui.BLANC, police = "sans-serif-light").apply { setPadding(0, ui.px(4), 0, ui.px(6)) })
    }

    protected fun astuce(t: String) = ui.texte(t, 13f, Ui.GRIS).apply { setPadding(ui.px(4), ui.px(14), ui.px(4), 0) }

    protected fun enArrierePlan(travail: () -> JSONObject?, fin: (JSONObject?) -> Unit) {
        Thread { val r = travail(); a.runOnUiThread { fin(r) } }.start()
    }
}

/* ======================= Quinté (Zaraki) ======================= */

class PageQuinte(a: Activity, ui: Ui) : Page(a, ui) {
    private val vueCourse = VueCourse(a, ui)
    private val zone = vueCourse.zone
    private var dernier = 0L

    init {
        enTete("QUINTÉ DU JOUR", "Les choix de Zaraki")
        contenu.addView(zone)
        contenu.addView(ui.bouton("Actualiser", principal = false) { dernier = 0; rafraichir() })
        contenu.addView(astuce("À dire : « Mbaku, donne-moi le quinté », « tes 5 chevaux pour la R1C4 », « pour le duel je joue 3, 7, 9 et 12 », « où en est le duel ? »"))
    }

    override fun rafraichir() {
        if (System.currentTimeMillis() - dernier < 3 * 60_000) return
        dernier = System.currentTimeMillis()
        zone.removeAllViews()
        zone.addView(ui.texte("Zaraki analyse la course…", 15f, Ui.GRIS).apply { setPadding(0, ui.px(20), 0, ui.px(20)) })
        enArrierePlan({ Cerveau.page(a, "/quinte") }) { vueCourse.afficher(it) { dernier = 0 } }
    }
}

/** Affichage d'une course analysée par Zaraki (carte, sélection, outsiders, duel, bilan) : pages Quinté et Courses. */
class VueCourse(val a: Activity, val ui: Ui) {
    val zone: LinearLayout = ui.colonne()

    fun afficher(j: JSONObject?, surErreur: () -> Unit = {}) {
        zone.removeAllViews()
        if (j == null) { zone.addView(ui.texte("Je n'arrive pas à joindre Zaraki. Vérifie internet puis touche Actualiser.", 15f, Ui.ROUGE)); surErreur(); return }
        val course = j.optJSONObject("course")
        if (course == null) {
            zone.addView(ui.texte(j.optString("erreur").ifBlank { "Pas de quinté aujourd'hui." }.replaceFirstChar { it.uppercase() }, 16f, Ui.GRIS)); return
        }
        // Carte de la course.
        val c = ui.carte()
        c.addView(ui.texte(course.optString("nom").ifBlank { "Quinté" }, 19f, Ui.BLANC, gras = true))
        val details = listOf(course.optString("reunion"), course.optString("hippodrome"), course.optString("heure"),
            course.optInt("distance").takeIf { it > 0 }?.let { "$it m" } ?: "", course.optString("discipline").lowercase().replaceFirstChar { it.uppercase() })
            .filter { it.isNotBlank() }.joinToString("  ·  ")
        c.addView(ui.texte(details, 13f, Ui.GRIS).apply { setPadding(0, ui.px(4), 0, ui.px(10)) })
        val puces = ui.rangee()
        puces.addView(ui.puce("${course.optInt("partants")} partants"))
        val ouv = course.optString("ouverture")
        if (ouv.isNotBlank()) puces.addView(ui.puce("Course $ouv", if (ouv == "ouverte") Ui.ROUGE else Ui.OR_CLAIR))
        if (course.optString("terrain").isNotBlank()) puces.addView(ui.puce(course.optString("terrain")))
        c.addView(puces)
        zone.addView(c)

        // Les 5 chevaux.
        zone.addView(ui.titre("LA SÉLECTION"))
        val sel = j.optJSONArray("selection") ?: JSONArray()
        for (i in 0 until sel.length()) zone.addView(cheval(sel.getJSONObject(i), i))

        val outs = j.optJSONArray("outsiders") ?: JSONArray()
        if (outs.length() > 0) {
            zone.addView(ui.titre("OUTSIDERS À SURVEILLER"))
            for (i in 0 until outs.length()) zone.addView(cheval(outs.getJSONObject(i), -1))
        }

        // Duel et bilan.
        val duel = j.optJSONObject("duel")
        val mon = j.optJSONObject("monDuel")
        if (duel != null) {
            zone.addView(ui.titre("LE DUEL : TOI CONTRE ZARAKI"))
            val d = ui.carte()
            val t = duel.optJSONObject("total") ?: JSONObject()
            val ligne = ui.ligne().apply { gravity = Gravity.CENTER }
            ligne.addView(score("Toi", t.optInt("moi"), Ui.OR))
            ligne.addView(ui.texte("–", 26f, Ui.GRIS, centre = true).apply { layoutParams = LinearLayout.LayoutParams(ui.px(40), -2) })
            ligne.addView(score("Zaraki", t.optInt("zaraki"), Ui.VIOLET))
            d.addView(ligne)
            val sem = duel.optJSONObject("semaine") ?: JSONObject()
            d.addView(ui.texte("${t.optInt("courses")} course(s) jouée(s) · cette semaine : ${sem.optInt("moi")} – ${sem.optInt("zaraki")}", 13f, Ui.GRIS, centre = true).apply { setPadding(0, ui.px(8), 0, 0) })
            if (mon != null && mon.has("moi")) {
                d.addView(ui.texte("Ton jeu pour ce quinté : ${listeNums(mon.optJSONArray("moi"))}", 14f, Ui.OR_CLAIR, centre = true).apply { setPadding(0, ui.px(6), 0, 0) })
            }
            zone.addView(d)
        }
        val bilan = j.optJSONObject("bilan")
        if (bilan != null && bilan.optInt("courses") > 0) {
            zone.addView(ui.titre("BILAN DE ZARAKI"))
            val b = ui.carte()
            b.addView(ui.texte("Gagnant dans ses 5 : ${bilan.optInt("gagnantDans5")} %", 16f, Ui.BLANC, gras = true))
            b.addView(ui.barre(bilan.optInt("gagnantDans5").toFloat()))
            b.addView(ui.texte("Tiercé dans ses 5 : ${bilan.optInt("tierceDans5")} %  ·  en moyenne ${bilan.optDouble("moyenneDans5", 0.0)} chevaux sur 5 à l'arrivée  ·  ${bilan.optInt("courses")} courses suivies", 13f, Ui.GRIS).apply { setPadding(0, ui.px(8), 0, 0) })
            zone.addView(b)
        }
    }

    private fun score(qui: String, n: Int, couleur: Int) = ui.colonne().apply {
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        addView(ui.texte("$n", 40f, couleur, gras = true, centre = true))
        addView(ui.texte(qui, 13f, Ui.GRIS, centre = true))
    }

    private fun listeNums(a: JSONArray?): String = if (a == null) "—" else (0 until a.length()).joinToString(", ") { a.opt(it).toString() }

    private fun cheval(o: JSONObject, rang: Int): View {
        val c = ui.carte()
        val l = ui.ligne()
        val premier = rang == 0
        l.addView(ui.pastille(o.optInt("num").toString(), if (rang >= 0) (if (premier) Ui.OR else 0x33F2C46D) else 0x337C5CFF,
            if (premier) android.graphics.Color.rgb(24, 16, 36) else Ui.OR_CLAIR))
        val info = ui.colonne().apply { setPadding(ui.px(12), 0, 0, 0); layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        info.addView(ui.texte(o.optString("cheval").ifBlank { "N° ${o.optInt("num")}" }, 16f, Ui.BLANC, gras = true))
        val bas = listOfNotNull(
            if (o.isNull("cote")) null else "cote ${o.optDouble("cote").let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }}",
            o.optString("signal").ifBlank { null },
            when (o.optString("avis")) { "POSITIF" -> "avis entraîneur positif"; "NEGATIF" -> "avis entraîneur négatif"; else -> null },
        ).joinToString("  ·  ")
        if (bas.isNotBlank()) info.addView(ui.texte(bas, 12f, Ui.GRIS))
        l.addView(info)
        if (!o.isNull("score")) l.addView(ui.texte("${o.optInt("score")}", 18f, Ui.OR, gras = true).apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
        c.addView(l)
        if (!o.isNull("score")) c.addView(ui.barre(o.optInt("score").toFloat(), if (rang >= 0) Ui.OR else Ui.VIOLET))
        return c
    }
}

/* ======================= Sentinelle ======================= */

class PageSentinelle(a: Activity, ui: Ui, private val demanderPermissions: (Array<String>) -> Unit) : Page(a, ui) {
    private val prefs = Sentinelle.prefs(a)
    private val etat = ui.texte("", 20f, Ui.BLANC, police = "sans-serif-light")
    private val bouton: TextView
    private val protections = ui.colonne()
    private val journal = ui.colonne()
    private lateinit var boutonControle: TextView
    private var controleEnCours = false
    companion object { const val REQ_ROLE = 41 }

    /** Bouton « Contrôler » : lance tout de suite un contrôle complet et dit le résultat à voix haute. */
    private fun controler() {
        if (controleEnCours) return
        if (!Sentinelle.active(a)) {
            Annonce.dire(a, "La sentinelle est coupée. Touche d'abord Activer la sentinelle, puis je pourrai contrôler ton téléphone.")
            boutonControle.text = "Active d'abord la sentinelle"
            boutonControle.postDelayed({ boutonControle.text = "Contrôler" }, 3000)
            return
        }
        controleEnCours = true
        boutonControle.text = "Contrôle en cours…"
        boutonControle.alpha = 0.6f
        val avant = Sentinelle.journal(a).size
        Thread {
            val ok = try { SentinelleJob.controler(a.applicationContext); true } catch (_: Exception) { false }
            val nouvelles = (Sentinelle.journal(a).size - avant).coerceAtLeast(0)
            a.runOnUiThread {
                controleEnCours = false
                boutonControle.alpha = 1f
                val (court, phrase) = when {
                    !ok -> "Contrôle impossible" to "Je n'ai pas pu finir le contrôle. Réessaie dans un instant."
                    nouvelles == 0 -> "✓ Tout va bien" to "Contrôle terminé. Rien à signaler, ton téléphone est protégé."
                    else -> "! $nouvelles alerte${if (nouvelles > 1) "s" else ""}" to "Contrôle terminé. J'ai trouvé $nouvelles problème${if (nouvelles > 1) "s" else ""}, regarde le journal des alertes."
                }
                boutonControle.text = court
                boutonControle.postDelayed({ if (!controleEnCours) boutonControle.text = "Contrôler" }, 4000)
                Annonce.dire(a, phrase)
                rafraichir()
            }
        }.start()
    }

    init {
        enTete("SENTINELLE", "Ton téléphone sous protection")
        contenu.addView(etat.apply { setPadding(0, 0, 0, ui.px(10)) })
        bouton = ui.bouton("") {
            if (Sentinelle.active(a)) Sentinelle.desactiver(a) else activer()
            rafraichir()
        }
        contenu.addView(bouton)
        contenu.addView(ui.titre("PROTECTIONS"))
        contenu.addView(protections)
        val l = ui.ligne()
        boutonControle = ui.bouton("Contrôler", principal = false) { controler() }
        l.addView(boutonControle.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = ui.px(6) } })
        l.addView(ui.bouton("Tester le bip", principal = false) { Sentinelle.bip(true) }
            .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = ui.px(6) } })
        contenu.addView(l)
        contenu.addView(ui.titre("JOURNAL DES ALERTES"))
        contenu.addView(journal)
        contenu.addView(astuce("À dire : « Mbaku, rapport sentinelle », « bloque le dernier numéro », « coupe la sentinelle »."))
    }

    private fun filtreAppelsOk(): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val rm = a.getSystemService(android.app.role.RoleManager::class.java) ?: return false
        return rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING)
    }

    private fun batterieOk() = a.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(a.packageName) == true

    override fun rafraichir() {
        val on = Sentinelle.active(a)
        val dernier = prefs.getLong("sentinelleDernier", 0L)
        val heure = if (dernier > 0) SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date(dernier)) else "—"
        etat.text = if (on) "En veille 24 h/24 · dernier contrôle $heure" else "La sentinelle est coupée"
        etat.setTextColor(if (on) Ui.VERT else Ui.GRIS)
        bouton.text = if (on) "Couper la sentinelle" else "Activer la sentinelle"

        protections.removeAllViews()
        fun ligne(ok: Boolean, titre: String, detail: String, reparer: (() -> Unit)?) {
            val c = ui.carte()
            val l = ui.ligne()
            l.addView(ui.pastille(if (ok) "✓" else "!", if (ok) 0x334ADE80 else 0x33FF7878, if (ok) Ui.VERT else Ui.ROUGE, 34))
            val t = ui.colonne().apply { setPadding(ui.px(12), 0, 0, 0); layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
            t.addView(ui.texte(titre, 15f, Ui.BLANC, gras = true))
            t.addView(ui.texte(detail, 12f, if (ok) Ui.GRIS else Ui.OR_CLAIR))
            l.addView(t)
            c.addView(l)
            if (!ok && reparer != null) c.setOnClickListener { reparer() }
            protections.addView(c)
        }
        val zOk = prefs.getBoolean("zarakiOk", true)
        ligne(on && zOk, "Zaraki et le cerveau de Mbaku", if (!on) "Surveillance coupée" else if (zOk) "Ils répondent. Redémarrage automatique en cas de panne." else "Zaraki ne répond plus, il redémarre…", null)
        ligne(on && filtreAppelsOk(), "Appels spam et démarchage",
            if (filtreAppelsOk()) "${prefs.getInt("appelsBloques", 0)} appel(s) bloqué(s)" else "Touche ici pour activer le filtre d'appels") {
            prefs.edit().remove("roleDemande").apply(); activer()
        }
        ligne(on && MessagesEcoute.autorise(a), "SMS, WhatsApp et mails d'arnaque",
            if (MessagesEcoute.autorise(a)) "${prefs.getInt("messagesSuspects", 0)} message(s) suspect(s) repéré(s)" else "Touche ici pour autoriser la lecture des notifications") {
            prefs.edit().remove("listenerDemande").apply(); activer()
        }
        ligne(on, "Applis, accès à l'écran, intrusions", if (on) "Contrôle toutes les 15 minutes" else "Surveillance coupée", null)
        ligne(batterieOk(), "Veille sans interruption",
            if (batterieOk()) "Android ne met pas Mbaku en pause" else "Touche ici pour qu'Android ne l'endorme pas") {
            prefs.edit().remove("batterieDemandee").apply(); activer()
        }

        journal.removeAllViews()
        val j = Sentinelle.journal(a).take(20)
        if (j.isEmpty()) journal.addView(ui.texte("Rien à signaler pour l'instant.", 14f, Ui.GRIS))
        val f = SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE)
        for (e in j) {
            val c = ui.carte()
            c.addView(ui.texte(f.format(Date(e.optLong("t"))) + "  ·  " + e.optString("titre"), 13f, Ui.OR_CLAIR, gras = true).apply { setPadding(0, 0, 0, ui.px(6)) })
            c.addView(ui.texte(e.optString("texte"), 13f, Ui.BLANC))
            journal.addView(c)
        }
    }

    /** Étapes, chacune demandée une fois : autorisations, notifications, filtre d'appels, batterie, puis activation. */
    fun activer() {
        val manque = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) manque += Manifest.permission.POST_NOTIFICATIONS
        if (a.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) manque += Manifest.permission.READ_CONTACTS
        if (manque.isNotEmpty() && !prefs.getBoolean("permsSentDemandees", false)) {
            prefs.edit().putBoolean("permsSentDemandees", true).apply()
            demanderPermissions(manque.toTypedArray()); return
        }
        if (!MessagesEcoute.autorise(a) && !prefs.getBoolean("listenerDemande", false)) {
            prefs.edit().putBoolean("listenerDemande", true).apply()
            Annonce.dire(a, "Active « Mbaku » dans la liste pour repérer les messages d'arnaque, puis reviens et touche encore Activer.")
            try { a.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) {}
            return
        }
        if (Build.VERSION.SDK_INT >= 29 && !filtreAppelsOk() && !prefs.getBoolean("roleDemande", false)) {
            prefs.edit().putBoolean("roleDemande", true).apply()
            val rm = a.getSystemService(android.app.role.RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_CALL_SCREENING)) {
                @Suppress("DEPRECATION")
                try { a.startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_SCREENING), REQ_ROLE); return } catch (_: Exception) {}
            }
        }
        if (!batterieOk() && !prefs.getBoolean("batterieDemandee", false)) {
            prefs.edit().putBoolean("batterieDemandee", true).apply()
            try {
                @SuppressLint("BatteryLife")
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${a.packageName}"))
                a.startActivity(i); return
            } catch (_: Exception) {}
        }
        Sentinelle.activer(a)
        rafraichir()
    }
}

/* ======================= YouTube & TikTok ======================= */

class PageReseaux(a: Activity, ui: Ui) : Page(a, ui) {
    private val zone = ui.colonne()
    private var dernier = 0L

    init {
        enTete("YOUTUBE & TIKTOK", "Tes vidéos automatiques")
        contenu.addView(zone)
        contenu.addView(ui.bouton("Actualiser", principal = false) { dernier = 0; rafraichir() })
        contenu.addView(astuce("À dire : « Mbaku, connecte YouTube », « combien j'ai d'abonnés ? », « comment marche ma dernière vidéo ? », « annule la vidéo »."))
    }

    override fun rafraichir() {
        if (System.currentTimeMillis() - dernier < 60_000) return
        dernier = System.currentTimeMillis()
        zone.removeAllViews()
        zone.addView(ui.texte("Je regarde tes comptes…", 15f, Ui.GRIS).apply { setPadding(0, ui.px(20), 0, ui.px(20)) })
        enArrierePlan({ Cerveau.page(a, "/reseaux") }) { afficher(it) }
    }

    private fun afficher(j: JSONObject?) {
        zone.removeAllViews()
        if (j == null) { zone.addView(ui.texte("Je n'arrive pas à joindre mon cerveau. Vérifie internet puis touche Actualiser.", 15f, Ui.ROUGE)); dernier = 0; return }
        for ((cle, nom, logo) in listOf(Triple("youtube", "YouTube", "▶"), Triple("tiktok", "TikTok", "♪"))) {
            val o = j.optJSONObject(cle) ?: JSONObject()
            val c = ui.carte()
            val l = ui.ligne()
            l.addView(ui.pastille(logo, if (cle == "youtube") 0x44FF4D4D else 0x4422D3EE, Ui.BLANC, 40))
            val t = ui.colonne().apply { setPadding(ui.px(12), 0, 0, 0); layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
            t.addView(ui.texte(nom, 17f, Ui.BLANC, gras = true))
            val connecte = o.optBoolean("connecte")
            t.addView(ui.texte(when {
                connecte -> "● Connecté"
                o.optBoolean("configure") -> "○ Pas encore connecté"
                else -> "○ Clé d'appli à créer (voir les étapes dans le chat)"
            }, 13f, if (connecte) Ui.VERT else Ui.GRIS))
            l.addView(t)
            c.addView(l)
            if (connecte && o.optString("stats").isNotBlank()) c.addView(ui.texte(o.optString("stats"), 13f, Ui.OR_CLAIR).apply { setPadding(0, ui.px(10), 0, 0) })
            if (!connecte && o.optBoolean("configure")) c.addView(ui.bouton("Connecter $nom") { connecter(cle) })
            zone.addView(c)
        }

        zone.addView(ui.titre("VIDÉOS AUTOMATIQUES"))
        val v = ui.carte()
        v.addView(ui.texte("Prochaine vidéo", 13f, Ui.GRIS))
        v.addView(ui.texte(j.optString("prochaineVideo").ifBlank { "bientôt" }.replaceFirstChar { it.uppercase() }, 19f, Ui.BLANC, gras = true))
        v.addView(ui.texte(j.optString("rythme"), 12f, Ui.GRIS).apply { setPadding(0, ui.px(4), 0, 0) })
        zone.addView(v)
        val d = j.optJSONObject("derniereVideo")
        if (d != null) {
            val c = ui.carte()
            c.addView(ui.texte("Dernière vidéo", 13f, Ui.GRIS))
            c.addView(ui.texte(d.optString("titre"), 16f, Ui.BLANC, gras = true))
            val statut = when (d.optString("statut")) { "publiee" -> "Publiée"; "annulee" -> "Annulée"; else -> "En attente de publication" }
            c.addView(ui.texte(statut, 13f, Ui.OR_CLAIR))
            d.optJSONObject("resultats")?.let { r -> r.keys().forEach { k -> c.addView(ui.texte("${if (k == "youtube") "YouTube" else "TikTok"} : ${r.optString(k)}", 12f, Ui.GRIS)) } }
            if (d.optString("statut") == "en_attente") c.addView(ui.bouton("Annuler cette vidéo", principal = false) {
                Thread { val m = Cerveau.annulerVideo(a); a.runOnUiThread { Annonce.dire(a, m); dernier = 0; rafraichir() } }.start()
            })
            zone.addView(c)
        }
    }

    private fun connecter(service: String) {
        Thread {
            val (url, erreur) = Cerveau.lien(a, service)
            a.runOnUiThread {
                if (url != null) a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                else Annonce.dire(a, erreur ?: "Je n'arrive pas à préparer la connexion.")
            }
        }.start()
    }
}
