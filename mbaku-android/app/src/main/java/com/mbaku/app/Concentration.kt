package com.mbaku.app

import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.text.Normalizer

/**
 * Mode concentration, entièrement à la voix :
 *   « mode concentration » / « concentre-moi 40 minutes »  → séance (25 min par défaut)
 *   « combien de temps il reste »                           → temps restant
 *   « arrête la concentration »                              → fin de séance
 * Pendant la séance, les notifications sont coupées si tu as autorisé « Ne pas déranger ».
 * À la fin, Mbaku te félicite et te propose une pause de 5 minutes.
 */
object Concentration {
    @Volatile var debut = 0L; private set
    @Volatile var duree = 0L; private set
    val active get() = debut > 0 && System.currentTimeMillis() < debut + duree
    val progression get() = if (!active) 0f else ((System.currentTimeMillis() - debut).toFloat() / duree).coerceIn(0f, 1f)
    val minutesRestantes get() = if (!active) 0 else (((debut + duree) - System.currentTimeMillis()) / 60_000 + 1).toInt()
    var seancesDuJour = 0; private set

    private val principal = Handler(Looper.getMainLooper())
    private var finSeance: Runnable? = null
    private var filtreAvant: Int? = null

    /** Renvoie la phrase à dire si la demande concerne la concentration, sinon null. */
    fun traiter(c: Context, phrase: String, dire: (String) -> Unit): String? {
        val s = simple(phrase)
        val parle = s.contains("concentr") || s.contains("focus") || s.contains("pomodoro")
        if (Regex("\\b(arrete|stop|termine|fin|annule|quitte)\\b").containsMatchIn(s) && parle) {
            if (!active) return "Aucune séance de concentration n'est en cours."
            arreter(c)
            return "Séance arrêtée. Bravo pour l'effort."
        }
        if (Regex("(combien|reste|restant)").containsMatchIn(s) && (parle || active) && s.contains("reste")) {
            return if (active) "Il te reste $minutesRestantes minute${if (minutesRestantes > 1) "s" else ""}. Tiens bon." else "Aucune séance n'est en cours."
        }
        val demande = parle && Regex("\\b(mode|lance|demarre|commence|active|aide|concentre moi|session|seance|mets)\\b|concentre moi").containsMatchIn(s)
        if (!demande) return null
        val min = Regex("(\\d+)\\s*(min|minute)").find(s)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(\\d+)\\s*(h|heure)").find(s)?.groupValues?.get(1)?.toIntOrNull()?.times(60)
            ?: if (s.contains("une heure")) 60 else if (s.contains("demi heure")) 30 else 25
        demarrer(c, min.coerceIn(1, 180), dire)
        val calme = if (couperNotifications(c)) " J'ai coupé les notifications." else ""
        return "C'est parti pour $min minutes de concentration.$calme Range ton téléphone, une seule tâche à la fois. Je te préviens à la fin."
    }

    private fun demarrer(c: Context, minutes: Int, dire: (String) -> Unit) {
        finSeance?.let { principal.removeCallbacks(it) }
        debut = System.currentTimeMillis()
        duree = minutes * 60_000L
        val app = c.applicationContext
        finSeance = Runnable {
            seancesDuJour++
            remettreNotifications(app)
            debut = 0
            dire("Séance terminée, bravo ! C'est ta séance numéro $seancesDuJour aujourd'hui. Lève-toi, bois de l'eau et fais une pause de cinq minutes.")
        }.also { principal.postDelayed(it, duree) }
    }

    fun arreter(c: Context) {
        finSeance?.let { principal.removeCallbacks(it) }
        finSeance = null
        debut = 0
        remettreNotifications(c.applicationContext)
    }

    private fun couperNotifications(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) return false
        if (filtreAvant == null) filtreAvant = nm.currentInterruptionFilter
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        return true
    }

    private fun remettreNotifications(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        val avant = filtreAvant ?: return
        filtreAvant = null
        if (nm.isNotificationPolicyAccessGranted) nm.setInterruptionFilter(avant)
    }

    fun simple(t: String) = Normalizer.normalize(t.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
}
