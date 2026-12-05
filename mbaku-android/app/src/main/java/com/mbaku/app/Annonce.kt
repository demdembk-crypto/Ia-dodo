package com.mbaku.app

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Les petites phrases de l'écran (bouton Contrôler, connexion d'un compte…) : Mbaku les dit à voix haute
 * au lieu de les écrire, puisque l'écran n'affiche plus ses réponses.
 */
object Annonce {
    private var tts: TextToSpeech? = null
    private var pret = false
    private var enAttente: String? = null

    fun dire(c: Context, t: String) {
        val propre = t.replace(Regex("[*#_`>]"), "").replace(Regex("\\s+"), " ").trim()
        if (propre.isEmpty()) return
        if (pret) { parler(c, propre); return }
        enAttente = propre
        if (tts == null) tts = TextToSpeech(c.applicationContext) { s ->
            pret = s == TextToSpeech.SUCCESS
            if (pret) {
                tts?.language = Locale.FRANCE
                enAttente?.let { parler(c, it) }
                enAttente = null
            }
        }
    }

    private fun parler(c: Context, t: String) {
        tts?.setSpeechRate(c.getSharedPreferences("mbaku", Context.MODE_PRIVATE).getFloat("vitesse", 1.1f))
        tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "ecran")
    }
}
