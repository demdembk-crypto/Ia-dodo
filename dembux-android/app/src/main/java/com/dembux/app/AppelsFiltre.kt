package com.dembux.app

import android.net.Uri
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallScreeningService
import android.annotation.TargetApi

/**
 * Filtre des appels (Android 10+) : bloque tout seul les numéros de démarchage officiels
 * et ceux que tu as fait bloquer (« Griot, bloque le dernier numéro »).
 * Les contacts et les numéros masqués ou étrangers passent toujours (médecin, famille…).
 */
@TargetApi(29)
class AppelsFiltre : CallScreeningService() {

    companion object {
        /** Préfixes réservés au démarchage commercial en France (ARCEP). */
        val DEMARCHAGE = listOf("0162", "0163", "0270", "0271", "0377", "0378", "0424", "0425", "0568", "0569", "0948", "0949")

        fun normaliser(n: String): String {
            val chiffres = n.filter { it.isDigit() || it == '+' }
            return when {
                chiffres.startsWith("+33") -> "0" + chiffres.drop(3)
                chiffres.startsWith("0033") -> "0" + chiffres.drop(4)
                else -> chiffres
            }
        }
    }

    override fun onScreenCall(details: Call.Details) {
        val passer = CallResponse.Builder().build()
        try {
            if (details.callDirection != Call.Details.DIRECTION_INCOMING || !Sentinelle.active(this)) {
                respondToCall(details, passer); return
            }
            val brut = details.handle?.schemeSpecificPart.orEmpty()
            val num = normaliser(brut)
            if (num.isEmpty() || estContact(brut)) { respondToCall(details, passer); return }

            val p = Sentinelle.prefs(this)
            val noire = p.getStringSet("listeNoire", emptySet()) ?: emptySet()
            val raison = when {
                num in noire -> "un numéro que tu as bloqué"
                DEMARCHAGE.any { num.startsWith(it) } -> "du démarchage commercial"
                else -> null
            }
            if (raison == null) {
                p.edit().putString("dernierInconnu", num).apply()
                respondToCall(details, passer); return
            }
            respondToCall(details, CallResponse.Builder()
                .setDisallowCall(true).setRejectCall(true)
                .setSkipCallLog(false).setSkipNotification(true)
                .build())
            p.edit().putInt("appelsBloques", p.getInt("appelsBloques", 0) + 1).apply()
            Sentinelle.alerter(this, "Appel bloqué", "${num.chunked(2).joinToString(" ")} : $raison.", false)
        } catch (_: Exception) {
            try { respondToCall(details, passer) } catch (_: Exception) {}
        }
    }

    private fun estContact(num: String): Boolean = try {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num))
        contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup._ID), null, null, null)?.use { it.count > 0 } ?: false
    } catch (_: Exception) { false }
}
