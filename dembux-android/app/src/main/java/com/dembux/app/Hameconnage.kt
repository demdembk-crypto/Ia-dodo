package com.dembux.app

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Repère les SMS, WhatsApp et mails d'arnaque (faux colis, fausse Ameli, CPF, amende, « maman j'ai changé de numéro »…).
 * Si un message est suspect : bip, alerte, et la notification piégée est retirée pour que tu ne touches pas au lien.
 * Le message reste dans ta messagerie, rien n'est supprimé.
 */
object Hameconnage {
    private val APPLIS = setOf(
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms",
        "com.whatsapp", "com.whatsapp.w4b", "com.google.android.gm", "com.microsoft.office.outlook",
        "org.telegram.messenger", "com.facebook.orca", "com.yahoo.mobile.client.android.mail"
    )

    private val LIEN = Regex("(https?://|www\\.|\\b[a-z0-9-]+\\.(com|fr|net|org|info|xyz|top|online|site|club|live|shop|icu|vip|app|link|ly|me|buzz|cfd|sbs|monster|click|support)\\b)")
    private val RACCOURCIS = Regex("\\b(bit\\.ly|tinyurl|cutt\\.ly|is\\.gd|rb\\.gy|shorturl|ow\\.ly|tiny\\.cc|t\\.ly|s\\.id|urlz)\\b")
    private val DOMAINES_LOUCHES = Regex("\\.(xyz|top|icu|online|site|club|live|shop|vip|buzz|cfd|sbs|monster|click|support)\\b")
    private val MOTS = listOf(
        "colis", "livraison", "frais de port", "douane", "carte vitale", "ameli", "cpf", "formation",
        "amende", "antai", "impots", "remboursement", "rembourse", "compte bloque", "compte suspendu",
        "verifiez", "verifier vos", "mettez a jour", "mise a jour de vos", "cliquez", "urgent", "dernier rappel",
        "votre carte", "felicitations", "gagne", "cadeau", "crypto", "bitcoin", "nouveau numero",
        "change de numero", "telephone est casse", "virement", "iban", "rib", "mot de passe", "identifiant",
        "chronopost", "colissimo", "la poste", "mondial relay", "dhl", "suspension", "expire", "regularis",
        "paiement en attente", "credit agricole", "societe generale", "banque postale", "netflix", "crit air"
    )
    private val vus = LinkedHashSet<String>()

    fun analyser(service: NotificationListenerService, sbn: StatusBarNotification) {
        if (sbn.packageName !in APPLIS || !Sentinelle.active(service)) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras
        val titre = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val corps = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (corps.isBlank()) return
        val cle = sbn.packageName + titre + corps
        synchronized(vus) {
            if (!vus.add(cle)) return
            while (vus.size > 200) vus.remove(vus.first())
        }

        val brut = corps.lowercase()
        val s = Sentinelle.simple(corps)
        var score = 0
        val lien = LIEN.containsMatchIn(brut)
        if (lien) score += 1
        if (RACCOURCIS.containsMatchIn(brut)) score += 2
        if (DOMAINES_LOUCHES.containsMatchIn(brut)) score += 2
        score += minOf(3, MOTS.count { s.contains(it) })
        // Expéditeur inconnu (numéro au lieu d'un nom de contact)
        if (Regex("^[+0-9 .()-]{6,}$").matches(titre.trim())) score += 1
        if (!lien && score < 4) return
        if (score < 3) return

        val de = titre.ifBlank { "un expéditeur inconnu" }
        val p = Sentinelle.prefs(service)
        p.edit().putInt("messagesSuspects", p.getInt("messagesSuspects", 0) + 1).apply()
        if (lien) {
            // Correction automatique : on retire la notification piégée pour qu'un clic ne t'emmène pas sur le faux site.
            try { service.cancelNotification(sbn.key) } catch (_: Exception) {}
            Sentinelle.alerter(service, "Arnaque probable de $de",
                "Message suspect avec un lien, j'ai masqué la notification. Ne clique sur aucun lien et ne donne jamais tes codes ou ta carte.", true)
        } else {
            Sentinelle.alerter(service, "Message douteux de $de",
                "Il ressemble à une arnaque. Ne réponds pas et n'envoie ni argent ni code.", false)
        }
    }
}
