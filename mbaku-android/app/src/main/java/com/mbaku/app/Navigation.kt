package com.mbaku.app

/** « Ouvre la page quinté », « montre la sentinelle », « va sur YouTube », « retour à l'accueil ». */
object Navigation {
    fun traiter(phrase: String): String? {
        val s = Concentration.simple(phrase)
        if (!Regex("\\b(ouvre|ouvrir|montre|affiche|va sur|va a|va dans|retour|retourne|reviens|page|onglet)\\b").containsMatchIn(s)) return null
        val (page, dit) = when {
            Regex("(toutes|tout) (les )?courses|les reunions|programme|page (des )?courses").containsMatchIn(s) -> 4 to "Voici toutes les courses du jour."
            Regex("quinte|course|cheva|turf|pmu").containsMatchIn(s) && Regex("page|onglet|ouvre|montre|affiche|va").containsMatchIn(s) -> 1 to "Voici la page Quinté."
            Regex("\\bchat\\b|\\bliens?\\b|conversation|historique").containsMatchIn(s) -> 5 to "Voici le chat."
            Regex("sentinel").containsMatchIn(s) -> 2 to "Voici la page Sentinelle."
            Regex("you ?tube|tik ?tok|reseau|video").containsMatchIn(s) && Regex("page|onglet").containsMatchIn(s) -> 3 to "Voici la page YouTube et TikTok."
            Regex("accueil|orbe|retour|reviens|retourne").containsMatchIn(s) -> 0 to "Retour à l'accueil."
            else -> return null
        }
        Etat.page(page)
        return dit
    }
}
