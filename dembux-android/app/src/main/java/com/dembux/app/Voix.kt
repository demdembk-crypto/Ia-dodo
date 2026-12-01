package com.dembux.app

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Choisit une voix d'homme française pour Griot.
 * Voix Google : « fr-fr-x-frd » et « fr-fr-x-frb » sont des voix masculines.
 * Si aucune voix d'homme n'est installée, on garde la voix française par défaut
 * et on la rend plus grave.
 */
object Voix {
    /**
     * « Endors-toi » (et ses variantes entendues par la reconnaissance vocale) :
     * Griot arrête d'écouter et coupe le micro.
     */
    fun estDodo(phrase: String): Boolean {
        val t = java.text.Normalizer.normalize(phrase.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "").replace(Regex("[^a-z ]"), " ")
        val mots = t.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return t.contains("endor") || t.contains("va dormir") || t.contains("au dodo") ||
            "dors" in mots || "dort" in mots || "dodo" in mots
    }

    private val HOMMES = listOf("fr-fr-x-frd", "fr-fr-x-frb", "male", "homme", "thomas", "paul", "henri")

    /** Renvoie le nom de la voix choisie, ou null si on a dû se contenter d'une voix rendue plus grave. */
    fun homme(tts: TextToSpeech): String? {
        tts.language = Locale.FRANCE
        val voix: Set<Voice> = try { tts.voices ?: emptySet() } catch (e: Exception) { emptySet() }
        val fr = voix.filter { it.locale.language == "fr" && (it.locale.country.isEmpty() || it.locale.country == "FR") }
        fun score(v: Voice): Int {
            val n = v.name.lowercase()
            val i = HOMMES.indexOfFirst { n.contains(it) || v.features.any { f -> f.lowercase().contains(it) } }
            if (i < 0) return -1
            // Préférer les voix déjà installées sur le téléphone (pas besoin d'Internet).
            val hors = !v.isNetworkConnectionRequired && !v.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            return (HOMMES.size - i) * 10 + (if (hors) 5 else 0) + (if (v.name.lowercase().contains("local")) 2 else 0)
        }
        val choix = fr.filter { score(it) >= 0 }.maxByOrNull { score(it) }
        return if (choix != null && tts.setVoice(choix) == TextToSpeech.SUCCESS) {
            tts.setPitch(0.95f)
            choix.name
        } else {
            tts.setPitch(0.75f) // voix par défaut, en plus grave
            null
        }
    }
}
