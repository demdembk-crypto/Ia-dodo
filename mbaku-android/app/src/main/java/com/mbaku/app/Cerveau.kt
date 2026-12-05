package com.mbaku.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/** Appels au cerveau MBAKU en ligne. À appeler hors du fil principal. */
object Cerveau {
    class Reponse(val texte: String, val recherche: Boolean)

    /**
     * Clé secrète propre à ce téléphone, créée au premier lancement et enregistrée auprès du cerveau.
     * Rien à taper : c'est ce qui permet une appli 100 % vocale.
     */
    private fun cle(c: Context): String {
        val p = c.getSharedPreferences("mbaku", Context.MODE_PRIVATE)
        p.getString("cle", null)?.let { return it }
        val b = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val k = b.joinToString("") { "%02x".format(it) }
        p.edit().putString("cle", k).apply()
        return k
    }

    private fun appaire(c: Context) = c.getSharedPreferences("mbaku", Context.MODE_PRIVATE).getBoolean("appaire", false)

    /** Lie ce téléphone au cerveau (une seule fois). Renvoie un message d'erreur, ou null si c'est bon. */
    fun appairer(c: Context): String? {
        if (appaire(c)) return null
        return try {
            val (code, json) = post("/appairer", JSONObject().put("cle", cle(c)), null)
            if (code in 200..299) {
                c.getSharedPreferences("mbaku", Context.MODE_PRIVATE).edit().putBoolean("appaire", true).apply(); null
            } else json.optString("error").ifEmpty { "Je n'arrive pas à me connecter à mon cerveau." }
        } catch (e: Exception) {
            "Pas de connexion internet."
        }
    }

    fun demander(c: Context, question: String): Reponse {
        appairer(c)?.let { return Reponse(it, false) }
        return try {
            var (code, json) = post("/ask", JSONObject().put("message", question), cle(c))
            if (code == 401) {
                // Le cerveau a oublié ce téléphone : on se relie et on réessaie une fois.
                c.getSharedPreferences("mbaku", Context.MODE_PRIVATE).edit().putBoolean("appaire", false).apply()
                appairer(c)?.let { return Reponse(it, false) }
                val r = post("/ask", JSONObject().put("message", question), cle(c)); code = r.first; json = r.second
            }
            when {
                code in 200..299 -> Reponse(json.optString("reponse").ifEmpty { "Je n'ai pas de réponse." }, json.optBoolean("recherche"))
                code == 429 -> Reponse("Je suis très sollicité, réessaie dans une minute.", false)
                else -> Reponse(json.optString("error").ifEmpty { "Mon cerveau a un souci, réessaie." }, false)
            }
        } catch (e: Exception) {
            Reponse("Je n'arrive pas à joindre mon cerveau. Vérifie internet.", false)
        }
    }

    private fun post(chemin: String, corps: JSONObject, cle: String?): Pair<Int, JSONObject> {
        val c = URL(BuildConfig.CERVEAU + chemin).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15_000
            c.readTimeout = 70_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            if (cle != null) c.setRequestProperty("Authorization", "Bearer $cle")
            c.outputStream.use { it.write(corps.toString().toByteArray()) }
            val code = c.responseCode
            val texte = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to (try { JSONObject(texte) } catch (e: Exception) { JSONObject() })
        } finally {
            c.disconnect()
        }
    }
}
