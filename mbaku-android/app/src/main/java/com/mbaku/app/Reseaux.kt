package com.mbaku.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * YouTube et TikTok à la voix :
 *   « connecte YouTube » / « connecte TikTok »  → ouvre la page officielle de connexion (tu touches « Autoriser »)
 *   « annule la vidéo »                          → la prochaine vidéo automatique n'est pas publiée
 * Les questions sur tes abonnés ou tes vues partent au cerveau, qui lit tes vrais comptes.
 */
object Reseaux {
    private const val CANAL = "mbaku_comptes"

    fun traiter(c: Context, phrase: String): String? {
        val s = Concentration.simple(phrase)
        val service = when {
            Regex("you ?tube").containsMatchIn(s) -> "youtube"
            Regex("tik ?tok|tiktok|tic tac|tictoc").containsMatchIn(s) -> "tiktok"
            else -> null
        }
        if (service != null && Regex("\\b(connecte|connecter|relie|relier|lie|branche|brancher|associe|ajoute|autorise)\\b").containsMatchIn(s)) {
            val nom = if (service == "youtube") "YouTube" else "TikTok"
            val (url, erreur) = Cerveau.lien(c, service)
            if (url == null) return erreur ?: "Je n'arrive pas à préparer la connexion à $nom."
            ouvrir(c, url, nom)
            return "J'ouvre la page de connexion $nom. Choisis ton compte et touche Autoriser, puis reviens me voir."
        }
        if (Regex("\\b(annule|annuler|stop|arrete|bloque|publie pas)\\b").containsMatchIn(s) && Regex("video|publication").containsMatchIn(s)) {
            return Cerveau.annulerVideo(c)
        }
        return null
    }

    /** Ouvre le lien ; si Android l'interdit (appli en arrière-plan), une notification le propose. */
    private fun ouvrir(c: Context, url: String, nom: String) {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { c.startActivity(i) } catch (_: Exception) {}
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CANAL) == null) {
                nm.createNotificationChannel(NotificationChannel(CANAL, "Connexion des comptes", NotificationManager.IMPORTANCE_HIGH))
            }
            val pi = PendingIntent.getActivity(c, nom.hashCode(), i, PendingIntent.FLAG_IMMUTABLE)
            nm.notify(nom.hashCode(), android.app.Notification.Builder(c, CANAL)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Connecter $nom à Mbaku")
                .setContentText("Touche ici si la page ne s'est pas ouverte")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build())
        } catch (_: Exception) {}
    }
}
