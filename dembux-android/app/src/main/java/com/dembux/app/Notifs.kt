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
