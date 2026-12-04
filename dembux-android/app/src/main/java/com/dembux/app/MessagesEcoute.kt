package com.dembux.app

import android.app.Notification
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Lit les notifications WhatsApp pour que Griot puisse annoncer les messages reçus
 * et y répondre à la voix (avec le bouton « Répondre » de la notification, sans ouvrir WhatsApp).
 * Rien ne quitte le téléphone : les messages restent en mémoire dans l'appli.
 */
class MessagesEcoute : NotificationListenerService() {

    /** Un message reçu. `conv` = nom de la discussion (contact ou groupe). */
    class Recu(val de: String, val texte: String, val conv: String, val quand: Long) {
        var lu = false
    }

    /** Une discussion WhatsApp à laquelle on peut répondre (bouton « Répondre » de la notification). */
    class Discussion(val nom: String, val repondre: Notification.Action)

    companion object {
        private val APPLIS = setOf("com.whatsapp", "com.whatsapp.w4b")
        val recus = mutableListOf<Recu>()
        val discussions = linkedMapOf<String, Discussion>()

        fun autorise(c: Context): Boolean {
            val liste = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: return false
            val moi = ComponentName(c, MessagesEcoute::class.java).flattenToString()
            return liste.split(':').any { it.equals(moi, true) }
        }
    }

    override fun onListenerConnected() {
        try { activeNotifications?.forEach { lire(it) } } catch (_: Exception) {}
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try { Hameconnage.analyser(this, sbn) } catch (_: Exception) {}
        try { lire(sbn) } catch (_: Exception) {}
    }

    private fun lire(sbn: StatusBarNotification) {
        if (sbn.packageName !in APPLIS) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras
        val titre = (ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?: ex.getCharSequence(Notification.EXTRA_TITLE))?.toString()?.trim().orEmpty()
        if (titre.isEmpty() || titre.equals("WhatsApp", true)) return

        val action = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        synchronized(recus) {
            if (action != null) {
                discussions.remove(titre)
                discussions[titre] = Discussion(titre, action)
                while (discussions.size > 30) discussions.remove(discussions.keys.first())
            }

            val msgs = mutableListOf<Pair<String, String>>()
            @Suppress("DEPRECATION")
            val tab = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
            tab?.forEach { p ->
                val b = p as? Bundle ?: return@forEach
                val texte = b.getCharSequence("text")?.toString()?.trim().orEmpty()
                @Suppress("DEPRECATION")
                val de = b.getCharSequence("sender")?.toString()
                    ?: (b.getParcelable("sender_person") as? Person)?.name?.toString()
                    ?: titre
                if (texte.isNotEmpty()) msgs += de to texte
            }
            if (msgs.isEmpty()) {
                val t = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                if (t.isNotEmpty() && !Regex("^\\d+ nouveaux messages").containsMatchIn(t)) msgs += titre to t
            }
            for ((de, texte) in msgs) {
                if (recus.any { it.conv == titre && it.texte == texte }) continue
                recus += Recu(de, texte, titre, sbn.postTime)
            }
            while (recus.size > 60) recus.removeAt(0)
        }
    }
}
