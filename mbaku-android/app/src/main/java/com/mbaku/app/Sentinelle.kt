package com.mbaku.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/**
 * Sentinelle Mbaku : veille 24 h/24 sur le téléphone et sur Zaraki.
 * Quand elle trouve un problème : un bip, une notification, et elle corrige elle-même ce qu'elle peut.
 * Tout est noté dans un journal que Mbaku lit à la voix (« Mbaku, rapport sentinelle »).
 */
object Sentinelle {
    private const val CANAL = "mbaku_sentinelle"
    private const val JOB = 77
    private const val CLE_JOURNAL = "journal_sentinelle"
    private var numNotif = 1000

    fun prefs(c: Context) = c.getSharedPreferences("mbaku", Context.MODE_PRIVATE)
    fun active(c: Context) = prefs(c).getBoolean("sentinelle", false)

    /** Lance (ou relance) le contrôle automatique toutes les 15 minutes, qui survit au redémarrage. */
    fun planifier(c: Context) {
        val js = c.getSystemService(JobScheduler::class.java) ?: return
        if (js.getPendingJob(JOB) != null) return
        val job = JobInfo.Builder(JOB, ComponentName(c, SentinelleJob::class.java))
            .setPeriodic(15 * 60_000L)
            .setPersisted(true)
            .build()
        try { js.schedule(job) } catch (_: Exception) {}
    }

    fun activer(c: Context) {
        prefs(c).edit().putBoolean("sentinelle", true).apply()
        planifier(c)
        Thread { try { SentinelleJob.controler(c.applicationContext) } catch (_: Exception) {} }.start()
    }

    fun desactiver(c: Context) {
        prefs(c).edit().putBoolean("sentinelle", false).apply()
        c.getSystemService(JobScheduler::class.java)?.cancel(JOB)
    }

    /* ---------------- Alerte : bip + notification + journal ---------------- */

    fun bip(grave: Boolean) {
        try {
            val flux = if (grave) AudioManager.STREAM_ALARM else AudioManager.STREAM_NOTIFICATION
            val tg = ToneGenerator(flux, if (grave) 100 else 80)
            val duree = if (grave) 1200 else 350
            tg.startTone(if (grave) ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD else ToneGenerator.TONE_PROP_BEEP2, duree)
            Handler(Looper.getMainLooper()).postDelayed({ try { tg.release() } catch (_: Exception) {} }, duree + 300L)
        } catch (_: Exception) {}
    }

    /**
     * @param grave true = bip fort (même en silencieux), false = petit bip.
     * @param action bouton de la notification pour régler le problème (désinstaller, ouvrir un réglage…).
     */
    fun alerter(c: Context, titre: String, texte: String, grave: Boolean, action: Pair<String, Intent>? = null) {
        noter(c, titre, texte)
        Cerveau.sentinelSignaler(c, titre, texte, grave)
        if (!active(c)) return
        bip(grave)
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CANAL) == null) {
                val canal = NotificationChannel(CANAL, "Sentinelle Mbaku", NotificationManager.IMPORTANCE_HIGH)
                canal.setSound(null, null) // le bip est joué par la sentinelle
                nm.createNotificationChannel(canal)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val ouvrir = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), flags)
            val b = Notification.Builder(c, CANAL)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("🛡️ $titre")
                .setContentText(texte)
                .setStyle(Notification.BigTextStyle().bigText(texte))
                .setContentIntent(ouvrir)
                .setAutoCancel(true)
            if (action != null) {
                val pi = PendingIntent.getActivity(c, numNotif, action.second.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
                b.addAction(Notification.Action.Builder(null, action.first, pi).build())
            }
            nm.notify(numNotif++, b.build())
            if (numNotif > 1100) numNotif = 1000
        } catch (_: Exception) {}
    }

    private fun noter(c: Context, titre: String, texte: String) {
        synchronized(this) {
            val p = prefs(c)
            val j = try { JSONArray(p.getString(CLE_JOURNAL, "[]")) } catch (_: Exception) { JSONArray() }
            j.put(JSONObject().put("t", System.currentTimeMillis()).put("titre", titre).put("texte", texte).put("lu", false))
            val garde = JSONArray()
            for (i in maxOf(0, j.length() - 40) until j.length()) garde.put(j.get(i))
            p.edit().putString(CLE_JOURNAL, garde.toString()).apply()
        }
    }

    /** Les dernières alertes, la plus récente en premier. */
    fun journal(c: Context): List<JSONObject> {
        val j = try { JSONArray(prefs(c).getString(CLE_JOURNAL, "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until j.length()).map { j.getJSONObject(it) }.reversed()
    }

    /* ---------------- Commandes vocales ---------------- */

    fun simple(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
            .replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Réponse de Mbaku si la phrase concerne la sentinelle, sinon null. */
    fun vocal(c: Context, phrase: String): String? {
        val s = simple(phrase)
        if (Regex("\\bbloque (le )?(dernier|ce) (numero|appel)").containsMatchIn(s)) {
            val num = prefs(c).getString("dernierInconnu", null) ?: return "Je n'ai pas d'appel inconnu récent à bloquer."
            val liste = (prefs(c).getStringSet("listeNoire", emptySet()) ?: emptySet()) + num
            prefs(c).edit().putStringSet("listeNoire", liste).apply()
            return "C'est fait, le numéro ${num.chunked(2).joinToString(" ")} est bloqué. Il ne pourra plus t'appeler."
        }
        if (Regex("\\bdebloque (tout|tous)").containsMatchIn(s)) {
            prefs(c).edit().remove("listeNoire").apply()
            return "J'ai vidé la liste des numéros bloqués."
        }
        if (!Regex("\\b(sentinel|sentinelle|sentinels|securite du telephone|rapport de securite|des intrusions?)\\b").containsMatchIn(s)) return null
        if (Regex("\\b(active|allume|lance|demarre)\\b").containsMatchIn(s)) {
            return if (active(c)) "La sentinelle est déjà en veille, 24 heures sur 24."
            else "Pour l'activer, j'ouvre la page Sentinelle : touche Activer, il faut quelques autorisations."
        }
        if (Regex("\\b(coupe|desactive|arrete|eteins)\\b").containsMatchIn(s)) {
            desactiver(c); return "Sentinelle coupée. Je ne surveille plus rien."
        }
        return rapport(c)
    }

    fun rapport(c: Context): String {
        val p = prefs(c)
        val etat = if (active(c)) "La sentinelle veille." else "Attention, la sentinelle est coupée."
        val j = try { JSONArray(p.getString(CLE_JOURNAL, "[]")) } catch (_: Exception) { JSONArray() }
        val depuis = System.currentTimeMillis() - 24 * 3600_000L
        val recents = (0 until j.length()).map { j.getJSONObject(it) }.filter { it.optLong("t") > depuis }
        val serveur = try { Cerveau.sentinelResume(c)?.let { " $it" } ?: "" } catch (_: Exception) { "" }
        if (recents.isEmpty()) return "$etat Rien à signaler sur le téléphone depuis 24 heures, tout est calme.$serveur"
        val nouveaux = recents.filter { !it.optBoolean("lu") }
        val aLire = (if (nouveaux.isNotEmpty()) nouveaux else recents).takeLast(6)
        for (i in 0 until j.length()) j.getJSONObject(i).put("lu", true)
        p.edit().putString(CLE_JOURNAL, j.toString()).apply()
        val intro = if (nouveaux.isNotEmpty()) "${nouveaux.size} nouvelle${if (nouveaux.size > 1) "s" else ""} alerte${if (nouveaux.size > 1) "s" else ""}"
        else "Pas de nouvelle alerte. Les dernières"
        return "$etat $intro : " + aLire.joinToString(" ") { it.optString("titre") + ". " + it.optString("texte") } + serveur
    }
}
