package com.dembux.app

import android.Manifest
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.telephony.SmsManager
import java.text.Normalizer

/**
 * Messages à la voix, gérés directement sur le téléphone (rien n'est envoyé au cerveau) :
 *   « lis mes messages »                    → Griot lit les nouveaux SMS et WhatsApp
 *   « réponds » / « réponds à Karim »       → « Qu'est-ce que je lui dis ? »
 *   « envoie un message à Karim »           → idem (SMS ; « … sur WhatsApp » pour WhatsApp)
 * Griot répète toujours le message et n'envoie qu'après « envoie » (ou « oui »).
 * « annule » abandonne, « modifie » fait redicter le texte.
 */
object Messagerie {

    /** Destinataire : un numéro (SMS) ou une discussion WhatsApp. */
    private class Dest(val nom: String, val numero: String?, val whatsapp: MessagesEcoute.Discussion?) {
        val canal get() = if (whatsapp != null) "sur WhatsApp" else "par SMS"
    }

    private sealed class Etat {
        object Rien : Etat()
        class Texte(val d: Dest) : Etat()
        class Confirmer(val d: Dest, val texte: String) : Etat()
        class OuiRepondre(val d: Dest) : Etat()
        class OuiSms(val d: Dest, val texte: String?) : Etat()
    }

    private var etat: Etat = Etat.Rien
    private var depuis = 0L
    /** Dernier message lu à voix haute : « réponds » sans prénom lui répond. */
    private var dernier: Dest? = null
    private val smsDejaLus = mutableSetOf<Long>()

    private fun passer(e: Etat) { etat = e; depuis = System.currentTimeMillis() }

    /** Renvoie la phrase à dire si la demande concerne les messages, sinon null (→ le cerveau répond). */
    @Synchronized
    fun traiter(c: Context, phrase: String): String? {
        if (etat != Etat.Rien && System.currentTimeMillis() - depuis > 3 * 60_000) etat = Etat.Rien
        val s = simple(phrase)
        try {
            when (val e = etat) {
                is Etat.Texte -> {
                    if (estNon(s)) return annuler()
                    val texte = phrase.trim()
                    passer(Etat.Confirmer(e.d, texte))
                    return "Je vais envoyer à ${e.d.nom} ${e.d.canal} : « $texte ». Je l'envoie ?"
                }
                is Etat.Confirmer -> {
                    if (estNon(s)) return annuler()
                    if (Regex("\\b(modifi|change|corrig|refai|recommence)").containsMatchIn(s)) {
                        passer(Etat.Texte(e.d)); return "D'accord. Qu'est-ce que je lui dis ?"
                    }
                    if (estOui(s)) { passer(Etat.Rien); return envoyer(c, e.d, e.texte) }
                    // Autre chose : c'est le nouveau texte.
                    passer(Etat.Confirmer(e.d, phrase.trim()))
                    return "Je vais plutôt envoyer : « ${phrase.trim()} ». Je l'envoie ?"
                }
                is Etat.OuiRepondre -> {
                    passer(Etat.Rien)
                    if (estOui(s)) { passer(Etat.Texte(e.d)); return "Qu'est-ce que je lui dis ?" }
                    if (estNon(s)) return "D'accord."
                }
                is Etat.OuiSms -> {
                    passer(Etat.Rien)
                    if (estOui(s)) {
                        return if (e.texte != null) { passer(Etat.Confirmer(e.d, e.texte)); "Je vais envoyer à ${e.d.nom} par SMS : « ${e.texte} ». Je l'envoie ?" }
                        else { passer(Etat.Texte(e.d)); "Qu'est-ce que je lui dis ?" }
                    }
                    if (estNon(s)) return "D'accord."
                }
                Etat.Rien -> {}
            }
            return nouvelleDemande(c, phrase, s)
        } catch (ex: SecurityException) {
            passer(Etat.Rien)
            return "Il me manque une autorisation. Ouvre l'appli Dembux et touche « Activer les messages »."
        } catch (ex: Exception) {
            passer(Etat.Rien)
            return "Je n'ai pas réussi : ${ex.message ?: "erreur inconnue"}."
        }
    }

    private fun annuler(): String { passer(Etat.Rien); return "D'accord, j'annule." }

    private fun estOui(s: String) = Regex("\\b(oui|ouais|envoie|envoies|envoi|envoyer|envoye|vas y|ok|okay|d accord|c est bon|confirme|go|parfait)\\b").containsMatchIn(s)
    private fun estNon(s: String) = Regex("\\b(non|annule|annuler|laisse tomber|stop|arrete|pas la peine|n envoie pas|envoie pas)\\b").containsMatchIn(s)

    /* ---------------- Nouvelles demandes ---------------- */

    private fun nouvelleDemande(c: Context, phrase: String, s: String): String? {
        val parleMessages = Regex("\\b(messages?|sms|textos?|whatsapp|whats app)\\b").containsMatchIn(s)
        val envoi = Regex("\\b(envoie|envoies|envoi|envoyer|ecris|ecrire|ecrit)\\b").containsMatchIn(s)

        // « réponds », « réponds à Karim », « réponds-lui que j'arrive »
        if (Regex("^(griot )?(repond|reponds|repondre)\\b").containsMatchIn(s)) return repondre(c, phrase)

        if (envoi && parleMessages) return envoyerA(c, phrase, s)

        if (parleMessages && Regex("\\b(lis|lire|lit|relis|j ai des|j ai recu|ai je|est ce que j ai|nouveaux?|recus?|quels|mes messages|des messages)\\b").containsMatchIn(s))
            return lire(c, s)
        return null
    }

    /** Ce qui suit « à » : le nom, puis éventuellement « que … » / « pour lui dire … » = le texte. */
    private fun nomEtTexte(phrase: String): Pair<String?, String?> {
        val p = phrase.trim().replace(Regex("\\s+(sur|par|via) (whatsapp|whats app|sms|texto)\\b", RegexOption.IGNORE_CASE), "")
        val m = Regex("(?:^|\\s)(?:à|a|au)\\s+(.+)$", RegexOption.IGNORE_CASE).find(p) ?: return null to null
        val reste = m.groupValues[1]
        val sep = Regex("\\s*(?:\\s(?:pour lui dire|pour dire|en lui disant|en disant|qui dit)(?:\\s+que)?\\s+|\\sque\\s+|\\squ['’]\\s*|:\\s*)", RegexOption.IGNORE_CASE).find(reste)
        return if (sep != null) reste.substring(0, sep.range.first).trim() to reste.substring(sep.range.last + 1).trim().ifEmpty { null }
        else reste.trim().trimEnd('.', '!', '?') to null
    }

    private fun envoyerA(c: Context, phrase: String, s: String): String {
        val (nom, texte) = nomEtTexte(phrase)
        if (nom.isNullOrBlank()) return "À qui veux-tu envoyer le message ? Dis par exemple : envoie un message à Karim."
        val veutWhatsapp = s.contains("whatsapp") || s.contains("whats app")
        return preparer(c, nom, texte, veutWhatsapp)
    }

    private fun repondre(c: Context, phrase: String): String {
        val (nom, texte) = nomEtTexte(phrase)
        // « réponds-lui que … » / « réponds que … » : texte sans nom.
        val texteSeul = texte ?: Regex("^(?:griot\\s+)?r[ée]ponds?(?:-lui|\\s+lui)?\\s+(?:que\\s+|qu['’])(.+)$", RegexOption.IGNORE_CASE)
            .find(phrase.trim())?.groupValues?.get(1)
        if (nom.isNullOrBlank() || nom.equals("lui", true)) {
            val d = dernier ?: return "À qui veux-tu répondre ? Dis par exemple : réponds à Karim."
            return demanderTexte(d, texteSeul)
        }
        // On préfère répondre là où la personne a écrit (WhatsApp si elle y a écrit).
        val wa = trouverDiscussion(nom)
        if (wa != null) return demanderTexte(Dest(wa.nom, null, wa), texte)
        return preparer(c, nom, texte, false)
    }

    private fun preparer(c: Context, nom: String, texte: String?, veutWhatsapp: Boolean): String {
        if (veutWhatsapp) {
            val wa = trouverDiscussion(nom)
            if (wa != null) return demanderTexte(Dest(wa.nom, null, wa), texte)
            val num = numeroContact(c, nom)
                ?: return "Sur WhatsApp, je ne peux répondre qu'à quelqu'un qui t'a écrit récemment, et je ne trouve pas $nom dans tes contacts."
            passer(Etat.OuiSms(Dest(num.first, num.second, null), texte))
            return "Sur WhatsApp, je ne peux répondre qu'à quelqu'un qui t'a écrit récemment. Je l'envoie à ${num.first} par SMS ?"
        }
        val num = numeroContact(c, nom) ?: return "Je ne trouve pas $nom dans tes contacts."
        return demanderTexte(Dest(num.first, num.second, null), texte)
    }

    private fun demanderTexte(d: Dest, texte: String?): String {
        if (!texte.isNullOrBlank()) {
            passer(Etat.Confirmer(d, texte))
            return "Je vais envoyer à ${d.nom} ${d.canal} : « $texte ». Je l'envoie ?"
        }
        passer(Etat.Texte(d))
        return "Qu'est-ce que je dis à ${d.nom} ?"
    }

    /* ---------------- Lire ---------------- */

    private class ALire(val dest: Dest, val annonce: String, val quand: Long)

    private fun lire(c: Context, s: String): String {
        val liste = mutableListOf<ALire>()
        val manque = mutableListOf<String>()

        // SMS non lus (3 derniers jours)
        if (c.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) {
            c.contentResolver.query(
                Uri.parse("content://sms/inbox"), arrayOf("_id", "address", "body", "date"),
                "read = 0 AND date > ?", arrayOf((System.currentTimeMillis() - 3 * 86_400_000L).toString()), "date DESC"
            )?.use { cur ->
                while (cur.moveToNext() && liste.size < 10) {
                    val id = cur.getLong(0)
                    if (id in smsDejaLus) continue
                    val num = cur.getString(1) ?: continue
                    val corps = cur.getString(2)?.trim().orEmpty()
                    val nom = nomDuNumero(c, num) ?: lisible(num)
                    smsDejaLus += id
                    liste += ALire(Dest(nom, num, null), "SMS de $nom : $corps", cur.getLong(3))
                }
            }
        } else manque += "les SMS"

        // WhatsApp (notifications reçues)
        if (MessagesEcoute.autorise(c)) {
            synchronized(MessagesEcoute.recus) {
                MessagesEcoute.recus.filter { !it.lu }.forEach { r ->
                    r.lu = true
                    val disc = MessagesEcoute.discussions[r.conv]
                    val qui = if (r.de == r.conv) r.de else "${r.de}, dans ${r.conv}"
                    liste += ALire(Dest(r.conv, null, disc), "WhatsApp de $qui : ${r.texte}", r.quand)
                }
            }
        } else manque += "WhatsApp"

        // « lis les messages de Karim »
        val filtre = Regex("\\bde ([a-z0-9 ]+)$").find(s)?.groupValues?.get(1)?.trim()
        val choisis = (if (filtre != null && filtre !in setOf("whatsapp", "sms")) liste.filter { simple(it.dest.nom).contains(filtre) } else liste)
            .sortedBy { it.quand }.takeLast(6)

        val note = if (manque.isEmpty()) "" else " Je ne peux pas encore lire ${manque.joinToString(" ni ")} : ouvre l'appli Dembux et touche « Activer les messages »."
        if (choisis.isEmpty()) return "Tu n'as pas de nouveau message.$note"

        dernier = choisis.last().dest
        val intro = if (choisis.size == 1) "Tu as un nouveau message." else "Tu as ${choisis.size} nouveaux messages."
        val corps = choisis.joinToString(" ") { it.annonce.trimEnd('.') + "." }
        return if (choisis.size == 1) {
            passer(Etat.OuiRepondre(choisis[0].dest))
            "$intro $corps$note Tu veux lui répondre ?"
        } else "$intro $corps$note Pour répondre, dis : réponds à, puis le prénom."
    }

    /* ---------------- Envoyer ---------------- */

    private fun envoyer(c: Context, d: Dest, texte: String): String {
        val wa = d.whatsapp
        if (wa != null) {
            val ri = wa.repondre.remoteInputs ?: return "Je ne peux plus répondre à cette discussion WhatsApp."
            val i = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            val b = Bundle()
            ri.forEach { b.putCharSequence(it.resultKey, texte) }
            RemoteInput.addResultsToIntent(ri, i, b)
            return try {
                wa.repondre.actionIntent.send(c, 0, i)
                dernier = d
                "C'est envoyé à ${d.nom} sur WhatsApp."
            } catch (e: Exception) {
                "WhatsApp a refusé l'envoi. Ouvre la discussion pour lui répondre."
            }
        }
        val num = d.numero ?: return "Je n'ai pas le numéro de ${d.nom}."
        if (c.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED)
            return "Je n'ai pas le droit d'envoyer des SMS. Ouvre l'appli Dembux et touche « Activer les messages »."
        @Suppress("DEPRECATION")
        val sms = if (Build.VERSION.SDK_INT >= 31) c.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        val parts = sms.divideMessage(texte)
        if (parts.size > 1) sms.sendMultipartTextMessage(num, null, parts, null, null)
        else sms.sendTextMessage(num, null, texte, null, null)
        dernier = d
        return "C'est envoyé à ${d.nom}."
    }

    /* ---------------- Contacts ---------------- */

    private fun trouverDiscussion(nom: String): MessagesEcoute.Discussion? {
        val cible = simple(nom)
        if (cible.isEmpty()) return null
        synchronized(MessagesEcoute.recus) {
            val ds = MessagesEcoute.discussions.values.reversed()
            return ds.firstOrNull { simple(it.nom) == cible }
                ?: ds.firstOrNull { simple(it.nom).split(' ').contains(cible) }
                ?: ds.firstOrNull { simple(it.nom).contains(cible) }
        }
    }

    /** (nom affiché, numéro) du contact le plus proche du nom dit. */
    private fun numeroContact(c: Context, nom: String): Pair<String, String>? {
        val chiffres = nom.filter { it.isDigit() || it == '+' }
        if (chiffres.length >= 6) return lisible(chiffres) to chiffres
        val cible = simple(nom)
        if (cible.isEmpty()) return null
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            throw SecurityException("contacts")
        var exact: Pair<String, String>? = null
        var mot: Pair<String, String>? = null
        var partiel: Pair<String, String>? = null
        c.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )?.use { cur ->
            while (cur.moveToNext()) {
                val affiche = cur.getString(0) ?: continue
                val tel = cur.getString(1) ?: continue
                val n = simple(affiche)
                when {
                    n == cible -> { exact = affiche to tel }
                    mot == null && n.split(' ').contains(cible) -> mot = affiche to tel
                    partiel == null && (n.contains(cible) || (n.length >= 3 && cible.contains(n))) -> partiel = affiche to tel
                }
                if (exact != null) break
            }
        }
        return exact ?: mot ?: partiel
    }

    private fun nomDuNumero(c: Context, num: String): String? {
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            c.contentResolver.query(
                Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num)),
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null
            )?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) { null }
    }

    /** « 0612345678 » est lu chiffre par chiffre plutôt que comme un grand nombre. */
    private fun lisible(num: String): String =
        if (num.any { it.isLetter() }) num else num.filter { it.isDigit() || it == '+' }.chunked(2).joinToString(" ")

    private fun simple(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "")
            .replace(Regex("[^a-z0-9+ ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
