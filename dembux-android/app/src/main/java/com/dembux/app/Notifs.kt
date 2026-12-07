package com.dembux.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Notifications envoyées par ZARAKI : rappels, tâches programmées (« tous les jours à 9 h, le quinté »)
 * et alertes graves de Sentinel. Relevées régulièrement, affichées, puis marquées comme lues.
 */
object Notifs {
    private const val CANAL = "zaraki"
    @Volatile private var enCours = false

    fun relever(c: Context) {
        if (enCours) return
        val token = c.getSharedPreferences("dembux", Context.MODE_PRIVATE).getString("token", null) ?: return
        enCours = true
        try {
            val liste = JSONObject(appel(BuildConfig.ZARAKI_URL + "/notifications", token, null) ?: return)
                .optJSONArray("notifications") ?: return
            if (liste.length() == 0) return
            val ids = JSONArray()
            for (i in 0 until liste.length()) {
                val n = liste.getJSONObject(i)
                afficher(c, n.optInt("id"), n.optString("titre"), n.optString("texte"), n.optString("source") == "sentinel")
                ids.put(n.optInt("id"))
            }
            appel(BuildConfig.ZARAKI_URL + "/notifications/lues", token, JSONObject().put("ids", ids))
        } catch (_: Exception) {
        } finally {
            enCours = false
        }
    }

    /** Deuxième avis de Sentinel côté Zaraki sur un message douteux : (verdict, raison) ou null. Hors du fil principal. */
    fun analyser(c: Context, texte: String, expediteur: String, type: String): Pair<String, String>? {
        val token = c.getSharedPreferences("dembux", Context.MODE_PRIVATE).getString("token", null) ?: return null
        return try {
            val r = JSONObject(appel(BuildConfig.ZARAKI_URL + "/sentinel/analyser", token,
                JSONObject().put("texte", texte.take(1500)).put("expediteur", expediteur.take(80)).put("type", type)) ?: return null)
            r.optString("verdict").ifEmpty { null }?.let { it to r.optString("raison") }
        } catch (_: Exception) { null }
    }

    /** Chaque alerte du téléphone est aussi notée dans le journal de Sentinel côté Zaraki. */
    fun signaler(c: Context, titre: String, texte: String, grave: Boolean) {
        val token = c.getSharedPreferences("dembux", Context.MODE_PRIVATE).getString("token", null) ?: return
        Thread {
            try {
                appel(BuildConfig.ZARAKI_URL + "/sentinel/evenement", token,
                    JSONObject().put("titre", titre).put("texte", texte).put("gravite", if (grave) "grave" else "attention"))
            } catch (_: Exception) {}
        }.start()
    }

    /** Résumé des alertes vues côté Zaraki (24 h), pour le rapport vocal. Hors du fil principal. */
    fun resumeServeur(c: Context): String? {
        val token = c.getSharedPreferences("dembux", Context.MODE_PRIVATE).getString("token", null) ?: return null
        return try {
            val r = JSONObject(appel(BuildConfig.ZARAKI_URL + "/sentinel", token, null) ?: return null)
            val n = r.optJSONArray("alertes_recentes")?.length() ?: 0
            if (n == 0) "Côté Zaraki, rien de grave." else "Côté Zaraki, $n alerte${if (n > 1) "s" else ""} récente${if (n > 1) "s" else ""}, la dernière : " +
                r.getJSONArray("alertes_recentes").getJSONObject(0).let { it.optString("type") + ", " + it.optString("detail") } + "."
        } catch (_: Exception) { null }
    }

    private fun afficher(c: Context, id: Int, titre: String, texte: String, grave: Boolean) {
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CANAL) == null) {
                nm.createNotificationChannel(NotificationChannel(CANAL, "Zaraki", NotificationManager.IMPORTANCE_HIGH))
            }
            val ouvrir = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            nm.notify(2000 + (id % 1000), Notification.Builder(c, CANAL)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle((if (grave) "🛡️ " else "") + titre)
                .setContentText(texte)
                .setStyle(Notification.BigTextStyle().bigText(texte))
                .setContentIntent(ouvrir)
                .setAutoCancel(true)
                .build())
        } catch (_: Exception) {}
    }

    private fun appel(url: String, token: String, corps: JSONObject?): String? {
        val co = URL(url).openConnection() as HttpURLConnection
        return try {
            co.connectTimeout = 10_000; co.readTimeout = 20_000
            co.setRequestProperty("Authorization", "Bearer $token")
            if (corps != null) {
                co.requestMethod = "POST"; co.doOutput = true
                co.setRequestProperty("Content-Type", "application/json")
                co.outputStream.use { it.write(corps.toString().toByteArray()) }
            }
            if (co.responseCode in 200..299) co.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            co.disconnect()
        }
    }
}
