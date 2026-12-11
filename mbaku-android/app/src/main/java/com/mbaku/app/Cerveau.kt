package com.mbaku.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/** Appels au cerveau MBAKU en ligne. À appeler hors du fil principal. */
object Cerveau {
    class Reponse(val texte: String, val recherche: Boolean, val liens: List<String> = emptyList())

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
                code in 200..299 -> Reponse(json.optString("reponse").ifEmpty { "Je n'ai pas de réponse." }, json.optBoolean("recherche"),
                    json.optJSONArray("liens")?.let { a -> List(a.length()) { a.optString(it) }.filter { it.startsWith("http") } } ?: emptyList())
                code == 429 -> Reponse("Je suis très sollicité, réessaie dans une minute.", false)
                else -> Reponse(json.optString("error").ifEmpty { "Mon cerveau a un souci, réessaie." }, false)
            }
        } catch (e: Exception) {
            Reponse("Je n'arrive pas à joindre mon cerveau. Vérifie internet.", false)
        }
    }

    /* ---------------- YouTube, TikTok et vidéos ---------------- */

    class Compte(val configure: Boolean, val connecte: Boolean)

    /** État des comptes YouTube et TikTok (null si le cerveau est injoignable). */
    fun comptes(c: Context): Map<String, Compte>? = try {
        appairer(c)
        val (code, j) = requete("GET", "/comptes", null, cle(c))
        if (code !in 200..299) null
        else listOf("youtube", "tiktok").associateWith { s ->
            val o = j.optJSONObject(s) ?: JSONObject()
            Compte(o.optBoolean("configure"), o.optBoolean("connecte"))
        }
    } catch (e: Exception) { null }

    /** Lien de connexion officiel (Google ou TikTok), ou le message d'erreur à dire. */
    fun lien(c: Context, service: String): Pair<String?, String?> = try {
        appairer(c)?.let { return null to it }
        val (code, j) = post("/lien", JSONObject().put("service", service), cle(c))
        if (code in 200..299) j.optString("url").ifEmpty { null } to null
        else null to j.optString("error").ifEmpty { "Je n'arrive pas à préparer la connexion." }
    } catch (e: Exception) { null to "Je n'arrive pas à joindre mon cerveau." }

    /** Annonces vocales en attente (vidéo prête, vidéo publiée…). */
    fun annonces(c: Context): List<String> = try {
        if (!appaire(c)) emptyList() else {
            val (code, j) = requete("GET", "/annonces", null, cle(c))
            val a = j.optJSONArray("annonces")
            // Pronos de confiance : écrits dans l'onglet Chat, sans être dits à voix haute.
            if (code in 200..299) j.optJSONArray("chat")?.let { ch ->
                for (i in 0 until ch.length()) ch.optString(i).takeIf { it.isNotBlank() }?.let { Journal.ajouter(c, "", it) }
            }
            if (code !in 200..299 || a == null) emptyList() else List(a.length()) { a.optString(it) }.filter { it.isNotBlank() }
        }
    } catch (e: Exception) { emptyList() }

    /** Page Quinté (analyse de Zaraki, duel, bilan) ou page YouTube & TikTok. null si injoignable. */
    fun page(c: Context, chemin: String): JSONObject? = try {
        appairer(c)
        val (code, j) = requete("GET", chemin, null, cle(c))
        if (code in 200..299) j else null
    } catch (e: Exception) { null }

    fun annulerVideo(c: Context): String = try {
        appairer(c)
        post("/video/annuler", JSONObject(), cle(c)).second.optString("reponse").ifEmpty { "Je n'ai pas pu annuler." }
    } catch (e: Exception) { "Je n'arrive pas à joindre mon cerveau pour annuler." }

    /* ---------------- Sentinel du téléphone, relié à Zaraki ---------------- */

    /** Deuxième avis de Sentinel (Zaraki) sur un message douteux : (verdict, raison) ou null. Hors du fil principal. */
    fun sentinelAnalyser(c: Context, texte: String, expediteur: String): Pair<String, String>? = try {
        if (!appaire(c)) null else {
            val (code, j) = post("/sentinel/analyser", JSONObject().put("texte", texte.take(1500)).put("expediteur", expediteur.take(80)).put("type", "message"), cle(c))
            if (code in 200..299) j.optString("verdict").ifEmpty { null }?.let { it to j.optString("raison") } else null
        }
    } catch (_: Exception) { null }

    /** Chaque alerte du téléphone est aussi notée dans le journal de Sentinel chez Zaraki. */
    fun sentinelSignaler(c: Context, titre: String, texte: String, grave: Boolean) {
        if (!appaire(c)) return
        Thread {
            try { post("/sentinel/evenement", JSONObject().put("titre", titre).put("texte", texte).put("gravite", if (grave) "grave" else "attention"), cle(c)) } catch (_: Exception) {}
        }.start()
    }

    /** Résumé des alertes vues côté Zaraki (24 h), pour le rapport vocal. Hors du fil principal. */
    fun sentinelResume(c: Context): String? = try {
        if (!appaire(c)) null else {
            val (code, j) = requete("GET", "/sentinel", null, cle(c))
            val a = j.optJSONArray("alertes_recentes")
            when {
                code !in 200..299 || a == null -> null
                a.length() == 0 -> "Côté Zaraki, rien de grave."
                else -> "Côté Zaraki, ${a.length()} alerte${if (a.length() > 1) "s" else ""} récente${if (a.length() > 1) "s" else ""}, la dernière : " +
                    a.getJSONObject(0).let { it.optString("type") + ", " + it.optString("detail") } + "."
            }
        }
    } catch (_: Exception) { null }

    private fun post(chemin: String, corps: JSONObject, cle: String?) = requete("POST", chemin, corps, cle)

    private fun requete(methode: String, chemin: String, corps: JSONObject?, cle: String?): Pair<Int, JSONObject> {
        val c = URL(BuildConfig.CERVEAU + chemin).openConnection() as HttpURLConnection
        try {
            c.requestMethod = methode
            c.connectTimeout = 15_000
            c.readTimeout = 70_000
            c.setRequestProperty("Content-Type", "application/json")
            if (cle != null) c.setRequestProperty("Authorization", "Bearer $cle")
            if (corps != null) {
                c.doOutput = true
                c.outputStream.use { it.write(corps.toString().toByteArray()) }
            }
            val code = c.responseCode
            val texte = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to (try { JSONObject(texte) } catch (e: Exception) { JSONObject() })
        } finally {
            c.disconnect()
        }
    }
}
