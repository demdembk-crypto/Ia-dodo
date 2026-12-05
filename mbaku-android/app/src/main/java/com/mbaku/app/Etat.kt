package com.mbaku.app

import android.os.Handler
import android.os.Looper

/** Ce que fait Mbaku en ce moment : partagé entre le service d'écoute et l'écran. */
enum class Phase(val libelle: String) {
    PREPARATION("Je me prépare…"),
    VEILLE("Dis « Mbaku »"),
    ECOUTE("Je t'écoute"),
    REFLEXION("Je réfléchis…"),
    RECHERCHE("Je cherche sur Internet…"),
    PAROLE("Mbaku parle"),
    ERREUR("Petit souci"),
}

object Etat {
    @Volatile var phase = Phase.PREPARATION; private set
    @Volatile var entendu = ""; private set
    @Volatile var reponse = ""; private set
    @Volatile var detail = ""; private set
    /** Niveau du micro (0..1), pour faire vibrer l'orbe pendant que tu parles. */
    @Volatile var niveau = 0f

    private val principal = Handler(Looper.getMainLooper())
    private val abonnes = mutableSetOf<() -> Unit>()

    fun abonner(f: () -> Unit) { abonnes += f; f() }
    fun desabonner(f: () -> Unit) { abonnes -= f }

    fun phase(p: Phase, detail: String = "") { phase = p; this.detail = detail; prevenir() }
    fun entendu(t: String) { entendu = t; prevenir() }
    fun reponse(t: String) { reponse = t; prevenir() }

    private fun prevenir() = principal.post { abonnes.toList().forEach { it() } }
}
