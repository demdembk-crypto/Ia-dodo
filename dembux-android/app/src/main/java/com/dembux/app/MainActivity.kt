package com.dembux.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    companion object {
        const val EXTRA_ECOUTER = "ecouter"
        private const val PERM_MICRO = 1
        private const val PERM_CONTACTS = 2
        private const val PERM_MOT = 3
        private const val PERM_MESSAGES = 4
        private const val PERM_SENTINELLE = 5
        private const val REQ_ROLE = 55
    }

    private val prefs by lazy { getSharedPreferences("dembux", MODE_PRIVATE) }
    private var token: String?
        get() = prefs.getString("token", null)
        set(v) { prefs.edit().apply { if (v == null) remove("token") else putString("token", v) }.apply() }

    private val chat = mutableListOf<Message>()
    private var tts: TextToSpeech? = null
    private var ttsPret = false
    private var reco: SpeechRecognizer? = null
    private var enEcoute = false
    private var enAttente = false
    private var ecouterAuDemarrage = false
    /** Mode conversation : après chaque réponse, Griot réécoute tout seul, jusqu'à « endors-toi ». */
    private var conversation = false

    private lateinit var fil: LinearLayout
    private lateinit var defile: ScrollView
    private lateinit var statut: TextView
    private lateinit var micro: Sphere
    private lateinit var saisie: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        ecouterAuDemarrage = intent?.getBooleanExtra(EXTRA_ECOUTER, false) == true
        if (token == null) ecranCode() else ecranPrincipal()
        intent?.let { MiseAJour.statut(this, it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (MiseAJour.statut(this, intent)) return
        if (intent.getBooleanExtra(EXTRA_ECOUTER, false) && token != null && ::micro.isInitialized) { montrer(1); conversation = true; ecouter() }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.let { Voix.homme(it) }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) { runOnUiThread { if (::micro.isInitialized) micro.etat = Sphere.Etat.PAROLE } }
                override fun onDone(id: String?) { runOnUiThread {
                    if (::micro.isInitialized && micro.etat == Sphere.Etat.PAROLE) micro.etat = Sphere.Etat.REPOS
                    // Griot a fini de parler : il rouvre le micro tout seul, sans retoucher la sphère.
                    if (id == "dembux" && conversation && !enEcoute && !enAttente && ::micro.isInitialized) ecouter()
                } }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { runOnUiThread { if (::micro.isInitialized) micro.etat = Sphere.Etat.REPOS } }
            })
            ttsPret = true
        }
    }

    override fun onDestroy() {
        reco?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }

    /* ---------------- Écran du code d'accès ---------------- */

    private fun ecranCode(erreur: String? = null) {
        val col = colonne().apply { gravity = Gravity.CENTER; setPadding(dp(32), dp(32), dp(32), dp(32)) }
        col.addView(texte("Dembux", 34f, true, R.color.accent).apply { gravity = Gravity.CENTER })
        col.addView(texte("Tape ton code d'accès", 16f, false, R.color.gris).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(24))
        })
        val champ = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(getColor(R.color.texte)); setHintTextColor(getColor(R.color.gris))
            hint = "Code"; gravity = Gravity.CENTER; textSize = 20f
            background = hud(coupe = 10f); setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        col.addView(champ, LinearLayout.LayoutParams(-1, -2))
        val err = texte(erreur ?: "", 14f, false, R.color.ecoute).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0) }
        val bouton = Button(this).apply { text = "Entrer"; textSize = 18f }
        col.addView(err)
        col.addView(bouton, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(16) })
        setContentView(col)

        fun valider() {
            val code = champ.text.toString().trim()
            if (code.isEmpty()) return
            bouton.isEnabled = false; err.text = ""
            Thread {
                try {
                    val t = Api.connexion(code)
                    runOnUiThread { token = t; ecranPrincipal() }
                } catch (e: Exception) {
                    runOnUiThread { bouton.isEnabled = true; err.text = e.message ?: "Erreur" }
                }
            }.start()
        }
        bouton.setOnClickListener { valider() }
        champ.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { valider(); true } else false }
    }

    /* ---------------- Écran principal ---------------- */

    private fun ecranPrincipal() {
        val racine = colonne().apply { setPadding(dp(16), dp(16), dp(16), dp(12)) }

        // En-tête façon Jarvis
        racine.addView(texte("ZARAKI · EN LIGNE", 13f, true, R.color.accent).apply {
            letterSpacing = 0.15f
            setPadding(dp(4), dp(4), dp(4), dp(8))
        })

        fil = colonne()
        defile = ScrollView(this).apply { addView(fil); isFillViewport = true }
        racine.addView(defile, LinearLayout.LayoutParams(-1, 0, 1f))

        if (chat.isEmpty()) {
            fil.addView(texte(
                "Touche la sphère et parle à Zaraki : le quinté du jour, tes messages, ouvrir une appli…",
                15f, false, R.color.gris
            ).apply { setPadding(dp(4), dp(16), dp(4), dp(16)) })
        } else chat.forEach { bulle(it) }

        statut = texte("Touche la sphère et parle", 15f, false, R.color.gris).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) }
        racine.addView(statut)

        // Sphère animée façon Jarvis : on la touche pour parler.
        micro = Sphere(this).apply {
            // Toucher la sphère réveille Griot ; la retoucher pendant qu'il écoute l'endort.
            setOnClickListener { if (enEcoute || conversation) endormir(false) else { conversation = true; ecouter() } }
        }
        val cadre = FrameLayout(this)
        cadre.addView(micro, FrameLayout.LayoutParams(dp(280), dp(280), Gravity.CENTER))
        racine.addView(cadre, LinearLayout.LayoutParams(-1, dp(290)))

        val ligne = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        saisie = EditText(this).apply {
            hint = "Ou écris ici…"; textSize = 16f
            setTextColor(getColor(R.color.texte)); setHintTextColor(getColor(R.color.gris))
            background = hud(coupe = 10f); setPadding(dp(14), dp(12), dp(14), dp(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEND) { envoyerSaisie(); true } else false }
        }
        ligne.addView(saisie, LinearLayout.LayoutParams(0, -2, 1f))
        ligne.addView(icone(R.drawable.ic_envoyer, 26, R.color.accent).apply {
            background = hud(true, 8f); setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Envoyer"; setOnClickListener { envoyerSaisie() }
        }, LinearLayout.LayoutParams(dp(54), dp(50)).apply { marginStart = dp(8) })
        racine.addView(ligne)

        // --- Onglets Courses et Suivi : les pages du site, déjà connectées ---
        web = creerWeb()
        reglages = ecranReglages()
        vueSentinelle = ecranSentinelle()
        accueil = ecranAccueil()

        val contenu = FrameLayout(this)
        contenu.addView(accueil, FrameLayout.LayoutParams(-1, -1))
        contenu.addView(web, FrameLayout.LayoutParams(-1, -1))
        contenu.addView(reglages, FrameLayout.LayoutParams(-1, -1))
        contenu.addView(vueSentinelle, FrameLayout.LayoutParams(-1, -1))
        contenu.addView(racine, FrameLayout.LayoutParams(-1, -1))
        vueParler = racine

        val barre = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = hud(false, 0f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        onglets.clear(); ongletIcones.clear(); ongletCases.clear()
        listOf(
            "Accueil" to R.drawable.ic_accueil, "Zaraki" to R.drawable.ic_zaraki, "Sentinel" to R.drawable.ic_bouclier,
            "Courses" to R.drawable.ic_courses, "Suivi" to R.drawable.ic_suivi, "Réglages" to R.drawable.ic_reglages
        ).forEachIndexed { i, (titre, ic) ->
            val case = colonne().apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6)); setOnClickListener { montrer(i) } }
            val im = icone(ic, 22, R.color.gris)
            val tv = texte(titre, 10.5f, true, R.color.gris).apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, 0) }
            case.addView(im); case.addView(tv)
            onglets += tv; ongletIcones += im; ongletCases += case
            barre.addView(case, LinearLayout.LayoutParams(0, dp(62), 1f))
        }

        val ecran = colonne()
        ecran.addView(contenu, LinearLayout.LayoutParams(-1, 0, 1f))
        ecran.addView(barre, LinearLayout.LayoutParams(-1, -2))
        setContentView(ecran)

        // À l'ouverture, on arrive toujours directement sur Zaraki et sa sphère.
        montrer(0)

        if (ecouterAuDemarrage) { ecouterAuDemarrage = false; montrer(1); conversation = true; micro.post { ecouter() } }
    }

    private var web: WebView? = null
    private var vueParler: View? = null
    private var reglages: View? = null
    private var vueSentinelle: View? = null
    private var ongletActuel = 0
    private val onglets = mutableListOf<TextView>()
    private val ongletIcones = mutableListOf<ImageView>()
    private val ongletCases = mutableListOf<View>()
    private var pageWeb = ""

    private fun ongletBouton(titre: String, action: () -> Unit) = texte(titre, 14f, true, R.color.gris).apply {
        gravity = Gravity.CENTER
        setOnClickListener { action() }
    }

    /** 0 = Accueil, 1 = Zaraki (sphère), 2 = Sentinel, 3 = Courses, 4 = Suivi (quinté & suivi), 5 = Réglages. */
    private fun montrer(i: Int) {
        ongletActuel = i
        accueil?.visibility = if (i == 0) View.VISIBLE else View.GONE
        vueParler?.visibility = if (i == 1) View.VISIBLE else View.GONE
        vueSentinelle?.visibility = if (i == 2) View.VISIBLE else View.GONE
        web?.visibility = if (i == 3 || i == 4) View.VISIBLE else View.GONE
        reglages?.visibility = if (i == 5) View.VISIBLE else View.GONE
        onglets.forEachIndexed { k, b ->
            val c = getColor(if (k == i) R.color.accent else R.color.gris)
            b.setTextColor(c); ongletIcones.getOrNull(k)?.setColorFilter(c)
            ongletCases.getOrNull(k)?.background = if (k == i) hud(true, 8f) else null
        }
        val url = when (i) { 3 -> BuildConfig.SERVEUR + "/courses"; 4 -> BuildConfig.SERVEUR + "/"; else -> null }
        if (url != null && url != pageWeb) { pageWeb = url; web?.loadUrl(url) }
        if (i == 0) majAccueil()
        if (i == 2) majSentinelle()
        if (i == 5) { majInterrupteurMot(); majMessages() }
    }

    /* ---------------- Accueil « Command Center » ---------------- */

    private var accueil: View? = null
    private var accSentinelle: LinearLayout? = null
    private var accSysteme: LinearLayout? = null
    private var accSaisie: EditText? = null
    private var zarakiEnLigne: Boolean? = null
    private var derniereVerifZaraki = 0L

    private fun hud(fort: Boolean = false, coupe: Float = 14f) = Hud(resources.displayMetrics.density, getColor(R.color.accent), fort, coupe)

    private fun icone(res: Int, taille: Int, couleur: Int) = ImageView(this).apply {
        setImageResource(res); setColorFilter(getColor(couleur))
        layoutParams = LinearLayout.LayoutParams(dp(taille), dp(taille))
    }

    private fun titrePanneau(t: String, res: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(icone(res, 20, R.color.accent))
        addView(texte(t, 13f, true, R.color.texte).apply { letterSpacing = 0.06f; setPadding(dp(8), 0, 0, 0) })
        setPadding(0, 0, 0, dp(8))
    }

    private fun ecranAccueil(): View {
        val col = colonne().apply { setPadding(dp(14), dp(10), dp(14), dp(16)) }

        // En-tête : menu (réglages) · titre chromé · alertes (sentinelle)
        val haut = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        haut.addView(icone(R.drawable.ic_menu, 22, R.color.accent).apply {
            background = hud(false, 9f); setPadding(dp(11), dp(11), dp(11), dp(11))
            contentDescription = "Réglages"; setOnClickListener { montrer(5) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        val titre = colonne().apply { gravity = Gravity.CENTER_HORIZONTAL }
        titre.addView(texte("DEMBUX CORE", 10f, true, R.color.accent).apply { gravity = Gravity.CENTER; letterSpacing = 0.22f })
        titre.addView(texte("ZARAKI", 40f, true, R.color.texte).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.06f
            typeface = Typeface.create(Typeface.DEFAULT_BOLD, Typeface.BOLD_ITALIC)
            setShadowLayer(dp(10).toFloat(), 0f, 0f, android.graphics.Color.rgb(47, 168, 255))
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val tv = v as TextView
                if (tv.paint.shader == null && tv.height > 0) {
                    tv.paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, tv.height.toFloat(),
                        intArrayOf(android.graphics.Color.WHITE, android.graphics.Color.rgb(191, 239, 255),
                            android.graphics.Color.rgb(79, 184, 255), android.graphics.Color.rgb(232, 251, 255)),
                        floatArrayOf(0f, 0.45f, 0.58f, 1f), android.graphics.Shader.TileMode.CLAMP)
                    tv.invalidate()
                }
            }
        })
        titre.addView(texte("ASSISTANT IA • CENTRE DE COMMANDE", 9f, true, R.color.texte).apply { gravity = Gravity.CENTER; letterSpacing = 0.12f })
        haut.addView(titre, LinearLayout.LayoutParams(0, -2, 1f))
        haut.addView(icone(R.drawable.ic_bouclier, 22, R.color.accent).apply {
            background = hud(false, 9f); setPadding(dp(11), dp(11), dp(11), dp(11))
            contentDescription = "Sentinelle"; setOnClickListener { montrer(2) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        col.addView(haut, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        // Sphère dansante centrale : on la touche pour parler
        val sphere = Sphere(this).apply { setOnClickListener { montrer(1); conversation = true; ecouter() } }
        val cadre = FrameLayout(this)
        cadre.addView(sphere, FrameLayout.LayoutParams(dp(240), dp(240), Gravity.CENTER))
        col.addView(cadre, LinearLayout.LayoutParams(-1, dp(244)))

        // Panneaux Sentinel et État système (état réel)
        val rangee = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        accSentinelle = colonne()
        val pS = colonne().apply {
            background = hud(); setPadding(dp(14), dp(14), dp(12), dp(14))
            addView(titrePanneau("SENTINEL", R.drawable.ic_bouclier)); addView(accSentinelle)
            setOnClickListener { montrer(2) }
        }
        accSysteme = colonne()
        val pE = colonne().apply {
            background = hud(); setPadding(dp(14), dp(14), dp(12), dp(14))
            addView(titrePanneau("ÉTAT SYSTÈME", R.drawable.ic_suivi)); addView(accSysteme)
            setOnClickListener { derniereVerifZaraki = 0L; zarakiEnLigne = null; majAccueil(); info("Vérification de Zaraki…") }
        }
        rangee.addView(pS, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(4) })
        rangee.addView(pE, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(4) })
        col.addView(rangee)

        // Bouton Z : parler à Griot
        val z = texte("Z", 30f, true, R.color.texte).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.DEFAULT_BOLD, Typeface.BOLD_ITALIC)
            setShadowLayer(dp(10).toFloat(), 0f, 0f, getColor(R.color.accent))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
                gradientRadius = dp(60).toFloat(); setGradientCenter(0.5f, 0.3f)
                colors = intArrayOf(android.graphics.Color.rgb(58, 140, 255), android.graphics.Color.rgb(10, 46, 112))
                setStroke(dp(3), android.graphics.Color.rgb(127, 230, 255))
            }
            elevation = dp(10).toFloat()
            contentDescription = "Parler à Griot"
            setOnClickListener { montrer(1); conversation = true; ecouter() }
        }
        val cadreZ = FrameLayout(this)
        cadreZ.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(android.graphics.Color.argb(40, 57, 198, 255))
                setStroke(dp(2), android.graphics.Color.argb(160, 57, 198, 255))
            }
        }, FrameLayout.LayoutParams(dp(220), dp(40), Gravity.CENTER))
        cadreZ.addView(z, FrameLayout.LayoutParams(dp(110), dp(56), Gravity.CENTER))
        col.addView(cadreZ, LinearLayout.LayoutParams(-1, dp(80)))

        // Tuiles : les vrais modules de Zaraki, chacun ouvre vraiment quelque chose
        val modules = listOf<Triple<String, Int, () -> Unit>>(
            Triple("Griot", R.drawable.ic_mic) { montrer(1); conversation = true; ecouter() },
            Triple("Quinté", R.drawable.ic_quinte) { montrer(4) },
            Triple("Duel", R.drawable.ic_duel) { montrer(1); envoyer("Où en est notre duel de pronostics sur le quinté aujourd'hui ?") },
            Triple("Résultats", R.drawable.ic_resultats) { montrer(1); envoyer("Donne-moi les arrivées du jour et compare-les à tes pronostics.") },
            Triple("Messages", R.drawable.ic_messages) { montrer(1); envoyer("lis mes messages") },
            Triple("Sentinelle", R.drawable.ic_bouclier) { montrer(2) },
            Triple("Mes applis", R.drawable.ic_applis) { montrer(1); info("Dis quelle appli ouvrir, par exemple « ouvre WhatsApp »."); conversation = true; ecouter() },
            Triple("Mémoire", R.drawable.ic_memoire) { montrer(1); envoyer("Qu'est-ce que tu as retenu de mes habitudes ?") },
            Triple("Veille IA", R.drawable.ic_veille) { montrer(1); envoyer("Y a-t-il de nouveaux modèles d'IA plus performants que ceux que tu utilises ?") },
            Triple("Réglages", R.drawable.ic_reglages) { montrer(5) },
        )
        for (r in modules.chunked(5)) {
            val l = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.forEachIndexed { k, (nom, ic, action) ->
                val tuile = colonne().apply {
                    gravity = Gravity.CENTER; background = hud(true, 11f)
                    setPadding(dp(2), dp(12), dp(2), dp(10)); setOnClickListener { action() }
                    contentDescription = nom
                    addView(icone(ic, 26, R.color.accent))
                    addView(texte(nom, 11f, true, R.color.texte).apply {
                        gravity = Gravity.CENTER; maxLines = 1
                        setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, TypedValue.COMPLEX_UNIT_SP)
                    }, LinearLayout.LayoutParams(-1, dp(18)).apply { topMargin = dp(5) })
                }
                l.addView(tuile, LinearLayout.LayoutParams(0, dp(82), 1f).apply {
                    if (k > 0) marginStart = dp(2); if (k < 4) marginEnd = dp(2); bottomMargin = dp(6)
                })
            }
            col.addView(l)
        }

        // Barre « Parle à Zaraki… »
        val barre = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = hud(true, 18f); setPadding(dp(16), dp(8), dp(8), dp(8))
        }
        val champ = EditText(this).apply {
            hint = "Parle à Zaraki…"; textSize = 16f; background = null
            setTextColor(getColor(R.color.texte)); setHintTextColor(getColor(R.color.gris))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        accSaisie = champ
        fun envoyerAccueil() {
            val q = champ.text.toString().trim()
            if (q.isEmpty()) { info("Écris d'abord ta question."); return }
            champ.setText(""); montrer(1); envoyer(q)
        }
        champ.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEND) { envoyerAccueil(); true } else false }
        barre.addView(champ, LinearLayout.LayoutParams(0, -2, 1f))
        barre.addView(icone(R.drawable.ic_envoyer, 24, R.color.accent).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10)); contentDescription = "Envoyer"
            setOnClickListener { envoyerAccueil() }
        }, LinearLayout.LayoutParams(dp(46), dp(46)))
        col.addView(barre, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        majAccueil()
        return ScrollView(this).apply {
            addView(col)
            // Fond spatial : halo bleu en haut qui se fond dans la nuit
            background = android.graphics.drawable.GradientDrawable().apply {
                gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
                gradientRadius = resources.displayMetrics.widthPixels * 1.1f
                setGradientCenter(0.5f, 0.18f)
                colors = intArrayOf(android.graphics.Color.rgb(16, 72, 150), android.graphics.Color.rgb(4, 26, 66), android.graphics.Color.rgb(1, 6, 18))
            }
        }
    }

    /** Remplit les panneaux de l'accueil avec l'état réel (rien d'inventé). */
    private fun majAccueil() {
        fun ligne(liste: LinearLayout, nom: String, ok: Boolean?, etat: String) {
            val l = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
            val couleur = when (ok) { true -> R.color.vert; false -> R.color.orange; null -> R.color.gris }
            l.addView(View(this).apply { background = getDrawable(R.drawable.rond)?.mutate()?.also { it.setTint(getColor(couleur)) } },
                LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) })
            l.addView(texte(nom, 12f, false, R.color.texte), LinearLayout.LayoutParams(0, -2, 1f))
            l.addView(texte(etat, 12f, true, couleur))
            liste.addView(l)
        }
        val on = Sentinelle.active(this)
        accSentinelle?.let { s ->
            s.removeAllViews()
            fun etat(ok: Boolean) = if (ok) "Actif" else "Off"
            ligne(s, "Surveillance", on, etat(on))
            val serveurs = on && prefs.getBoolean("zarakiOk", true)
            ligne(s, "Serveurs", serveurs, etat(serveurs))
            val appels = on && filtreAppelsOk()
            ligne(s, "Appels spam", appels, etat(appels))
            val arnaques = on && MessagesEcoute.autorise(this)
            ligne(s, "Anti-arnaque", arnaques, etat(arnaques))
            val veille = on && batterieOk()
            ligne(s, "Veille 24 h/24", veille, etat(veille))
        }
        accSysteme?.let { s ->
            s.removeAllViews()
            ligne(s, "Zaraki IA", zarakiEnLigne, when (zarakiEnLigne) { true -> "En ligne"; false -> "Hors ligne"; null -> "…" })
            ligne(s, "Sentinel", on, if (on) "Actif" else "Coupé")
            val alertes = Sentinelle.journal(this).count { it.optLong("t") > System.currentTimeMillis() - 24 * 3600_000L }
            ligne(s, "Alertes 24 h", alertes == 0, alertes.toString())
            ligne(s, "Appels bloqués", true, prefs.getInt("appelsBloques", 0).toString())
            ligne(s, "Version", true, BuildConfig.VERSION_NAME)
        }
        if (System.currentTimeMillis() - derniereVerifZaraki > 60_000) {
            derniereVerifZaraki = System.currentTimeMillis()
            Thread {
                val ok = try {
                    val co = java.net.URL(BuildConfig.ZARAKI_URL + "/etat").openConnection() as java.net.HttpURLConnection
                    co.connectTimeout = 10_000; co.readTimeout = 15_000
                    try { co.responseCode in 200..499 } finally { co.disconnect() }
                } catch (_: Exception) { false }
                runOnUiThread { zarakiEnLigne = ok; if (ongletActuel == 0) majAccueil() }
            }.start()
        }
    }

    private fun info(t: String) {
        if (::statut.isInitialized) statut.text = t
        Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    }

    /** Onglet Réglages : mot magique, messages, déconnexion. */
    private fun ecranReglages(): View {
        val col = colonne().apply { setPadding(dp(20), dp(24), dp(20), dp(20)) }
        col.addView(texte("Réglages", 24f, true, R.color.texte).apply { setPadding(0, 0, 0, dp(16)) })
        fun ligneReglage(v: TextView, action: () -> Unit) {
            v.setPadding(dp(16), dp(16), dp(16), dp(16))
            v.background = hud(coupe = 10f)
            v.setOnClickListener { action() }
            col.addView(v, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
        interrupteurMot = texte("", 15f, true, R.color.accent)
        ligneReglage(interrupteurMot!!) { basculerMot() }
        boutonMessages = texte("", 15f, true, R.color.accent)
        ligneReglage(boutonMessages!!) { activerMessages() }
        ligneReglage(texte("Voix et consignes de Zaraki (onglet Réglages du site)", 15f, false, R.color.texte)) {
            montrer(4)
        }
        ligneReglage(texte("🛡️ Sentinelle (onglet Sentinel)", 15f, false, R.color.texte)) { montrer(2) }
        ligneReglage(texte("Se déconnecter", 15f, false, R.color.gris)) {
            token = null; chat.clear()
            WebStorage.getInstance().deleteAllData()
            web?.destroy(); web = null; pageWeb = ""
            ecranCode()
        }
        majInterrupteurMot(); majMessages()
        return ScrollView(this).apply { addView(col); setBackgroundColor(getColor(R.color.fond)) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun creerWeb(): WebView = WebView(this).apply {
        setBackgroundColor(getColor(R.color.fond))
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                // Dans l'app, l'onglet « Dembux » du site (micro web, bloqué dans l'app) fait doublon
                // avec l'onglet « 🎙 Parler » : on le cache et on revient sur le quinté s'il était ouvert.
                view.evaluateJavascript(
                    "(function(){if(!document.getElementById('dbx-app')){var s=document.createElement('style');" +
                        "s.id='dbx-app';s.textContent='.nav button[data-tab=chat],#tab-chat{display:none!important}';" +
                        "document.head.appendChild(s);}" +
                        "var c=document.querySelector('.nav button[data-tab=chat]');" +
                        "if(c&&c.getAttribute('aria-selected')==='true'){var q=document.querySelector('.nav button[data-tab=quinte]');if(q)q.click();}})()",
                    null
                )
                // Donne au site le même accès que l'app : pas besoin de retaper le code.
                // Récupère les consignes écrites dans Réglages pour l'onglet Parler.
                view.evaluateJavascript("localStorage.getItem('as_consigne')") { v ->
                    val c = try { if (v == null || v == "null") "" else org.json.JSONObject("{\"v\":$v}").optString("v") } catch (e: Exception) { "" }
                    val propre = try { if (c.startsWith("\"")) org.json.JSONObject("{\"v\":$c}").optString("v") else c } catch (e: Exception) { c }
                    prefs.edit().putString("consigne", propre).apply()
                }
                view.evaluateJavascript("localStorage.getItem('as_rate')") { v ->
                    val r = v?.trim('"')?.toFloatOrNull()
                    if (r != null && r in 0.5f..2f) prefs.edit().putFloat("vitesse", r).apply()
                }
                val t = token ?: return
                if (!t.matches(Regex("[0-9a-f.]+"))) return
                view.evaluateJavascript(
                    "(function(){var t=JSON.stringify('$t');" +
                        "if(localStorage.getItem('as_token')!==t){localStorage.setItem('as_token',t);location.reload();}})()",
                    null
                )
            }
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                // Les liens extérieurs (sources) s'ouvrent dans le navigateur.
                if (req.url.host == Uri.parse(BuildConfig.SERVEUR).host) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, req.url)) } catch (_: Exception) {}
                return true
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.visibility == View.VISIBLE && w.canGoBack()) w.goBack()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    /* ---------------- Sentinelle ---------------- */

    private var sentEtat: TextView? = null
    private var sentBouton: TextView? = null
    private var sentProtections: LinearLayout? = null
    private var sentJournal: LinearLayout? = null

    private fun ecranSentinelle(): View {
        val col = colonne().apply { setPadding(dp(20), dp(24), dp(20), dp(20)) }
        col.addView(texte("SENTINELLE", 13f, true, R.color.accent).apply { letterSpacing = 0.15f })
        sentEtat = texte("", 22f, true, R.color.texte).apply { setPadding(0, dp(6), 0, dp(14)) }
        col.addView(sentEtat)

        fun carte(v: TextView, action: () -> Unit) = v.apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = hud(coupe = 10f)
            setOnClickListener { action() }
        }
        sentBouton = carte(texte("", 16f, true, R.color.accent)) {
            if (Sentinelle.active(this)) { Sentinelle.desactiver(this); info("Sentinelle coupée.") } else activerSentinelle()
            majSentinelle()
        }.apply { gravity = Gravity.CENTER }
        col.addView(sentBouton, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) })

        col.addView(texte("Protections", 17f, true, R.color.texte).apply { setPadding(0, 0, 0, dp(8)) })
        sentProtections = colonne()
        col.addView(sentProtections)

        val boutons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(18)) }
        boutons.addView(carte(texte("🔍 Contrôler", 14f, true, R.color.accent)) {
            if (!Sentinelle.active(this)) { info("Active d'abord la sentinelle."); return@carte }
            info("Contrôle en cours…")
            Thread {
                try { SentinelleJob.controler(applicationContext) } catch (_: Exception) {}
                runOnUiThread { majSentinelle(); info("Contrôle terminé.") }
            }.start()
        }.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        boutons.addView(carte(texte("🔊 Tester le bip", 14f, true, R.color.accent)) { Sentinelle.bip(true) }
            .apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        col.addView(boutons)

        col.addView(texte("Journal des alertes", 17f, true, R.color.texte).apply { setPadding(0, 0, 0, dp(8)) })
        sentJournal = colonne()
        col.addView(sentJournal)
        col.addView(texte("Astuce : dis « Griot, rapport sentinelle » pour l'entendre, ou « Griot, bloque le dernier numéro ».",
            13f, false, R.color.gris).apply { setPadding(0, dp(14), 0, 0) })

        majSentinelle()
        return ScrollView(this).apply { addView(col); setBackgroundColor(getColor(R.color.fond)) }
    }

    private fun filtreAppelsOk(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 29) return false
        val rm = getSystemService(android.app.role.RoleManager::class.java) ?: return false
        return rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING)
    }

    private fun batterieOk() = getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true

    private fun majSentinelle() {
        val on = Sentinelle.active(this)
        val dernier = prefs.getLong("sentinelleDernier", 0L)
        val heure = if (dernier > 0) java.text.SimpleDateFormat("HH:mm", Locale.FRANCE).format(java.util.Date(dernier)) else "—"
        sentEtat?.text = if (on) "🛡️ En veille 24 h/24\nDernier contrôle : $heure" else "⚠️ Sentinelle coupée"
        sentEtat?.setTextColor(getColor(if (on) R.color.texte else R.color.gris))
        sentBouton?.text = if (on) "Couper la sentinelle" else "🛡️ Activer la sentinelle"

        sentProtections?.let { liste ->
            liste.removeAllViews()
            fun ligne(ok: Boolean, titre: String, detail: String, reparer: (() -> Unit)?) {
                val v = texte((if (ok) "✅ " else "⚠️ ") + titre + "\n" + detail, 14f, false, if (ok) R.color.texte else R.color.accent)
                v.setPadding(dp(14), dp(12), dp(14), dp(12))
                v.background = hud(coupe = 10f)
                if (!ok && reparer != null) v.setOnClickListener { reparer() }
                liste.addView(v, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
            val zOk = prefs.getBoolean("zarakiOk", true)
            ligne(on && zOk, "Zaraki et serveurs", if (!on) "Surveillance coupée" else if (zOk) "Ils répondent. Redémarrage automatique en cas de panne." else "Zaraki ne répond plus, il redémarre…", null)
            ligne(on && filtreAppelsOk(), "Appels spam et démarchage",
                if (filtreAppelsOk()) "${prefs.getInt("appelsBloques", 0)} appel(s) bloqué(s)" else "Touche ici pour activer le filtre d'appels") {
                prefs.edit().remove("roleDemande").apply(); activerSentinelle()
            }
            ligne(on && MessagesEcoute.autorise(this), "SMS, WhatsApp et mails d'arnaque",
                if (MessagesEcoute.autorise(this)) "${prefs.getInt("messagesSuspects", 0)} message(s) suspect(s) repéré(s)" else "Touche ici pour autoriser la lecture des notifications") {
                prefs.edit().remove("listenerDemande").apply(); activerSentinelle()
            }
            ligne(on, "Applis, accès à l'écran, intrusions", if (on) "Contrôle toutes les 15 minutes" else "Surveillance coupée", null)
            ligne(batterieOk(), "Veille sans interruption",
                if (batterieOk()) "Android ne met pas la sentinelle en pause" else "Touche ici pour qu'Android ne l'endorme pas") {
                prefs.edit().remove("batterieDemandee").apply(); activerSentinelle()
            }
        }

        sentJournal?.let { liste ->
            liste.removeAllViews()
            val j = Sentinelle.journal(this).take(20)
            if (j.isEmpty()) liste.addView(texte("Rien à signaler pour l'instant.", 14f, false, R.color.gris))
            val f = java.text.SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE)
            for (e in j) {
                val v = texte(f.format(java.util.Date(e.optLong("t"))) + " · " + e.optString("titre") + "\n" + e.optString("texte"), 13f, false, R.color.texte)
                v.setPadding(dp(14), dp(10), dp(14), dp(10))
                v.background = hud(coupe = 10f)
                liste.addView(v, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            }
        }
    }

    /** Étapes, chacune demandée une fois : autorisations, notifications, filtre d'appels, batterie, puis activation. */
    private fun activerSentinelle() {
        val manque = mutableListOf<String>()
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) manque += Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) manque += Manifest.permission.READ_CONTACTS
        if (manque.isNotEmpty() && !prefs.getBoolean("permsSentDemandees", false)) {
            prefs.edit().putBoolean("permsSentDemandees", true).apply()
            requestPermissions(manque.toTypedArray(), PERM_SENTINELLE); return
        }
        if (!MessagesEcoute.autorise(this) && !prefs.getBoolean("listenerDemande", false)) {
            prefs.edit().putBoolean("listenerDemande", true).apply()
            info("Active « Dembux » dans la liste pour repérer les messages d'arnaque, puis reviens et touche encore Activer.")
            try { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) {}
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 29 && !filtreAppelsOk() && !prefs.getBoolean("roleDemande", false)) {
            prefs.edit().putBoolean("roleDemande", true).apply()
            val rm = getSystemService(android.app.role.RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_CALL_SCREENING)) {
                @Suppress("DEPRECATION")
                try { startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_SCREENING), REQ_ROLE); return } catch (_: Exception) {}
            }
        }
        if (!batterieOk() && !prefs.getBoolean("batterieDemandee", false)) {
            prefs.edit().putBoolean("batterieDemandee", true).apply()
            try {
                @SuppressLint("BatteryLife")
                val i = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                startActivity(i); return
            } catch (_: Exception) {}
        }
        Sentinelle.activer(this)
        Sentinelle.bip(false)
        info("Sentinelle activée : elle veille 24 h/24.")
        majSentinelle(); majAccueil()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_ROLE) activerSentinelle()
    }

    /* ---------------- Mot magique « Griot » ---------------- */

    private var interrupteurMot: TextView? = null
    private var boutonMessages: TextView? = null

    private val PERMS_MESSAGES = arrayOf(
        Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS
    )

    private fun messagesOk() = PERMS_MESSAGES.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } &&
        MessagesEcoute.autorise(this)

    private fun majMessages() {
        boutonMessages?.text = if (messagesOk()) "✅ Messages SMS et WhatsApp activés pour Griot"
        else "✉️ Activer les messages (Griot lit et envoie tes SMS et WhatsApp)"
    }

    /** 1) SMS + contacts, 2) accès aux notifications (pour WhatsApp). */
    private fun activerMessages() {
        val manque = PERMS_MESSAGES.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (manque.isNotEmpty()) { requestPermissions(manque.toTypedArray(), PERM_MESSAGES); return }
        if (!MessagesEcoute.autorise(this)) {
            info("Active « Dembux » dans la liste. Si c'est grisé : Réglages > Applis > Dembux > ⋮ > Autoriser les paramètres restreints, puis reviens.")
            try { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) {}
            return
        }
        majMessages()
        info("C'est prêt. Dis par exemple : « lis mes messages » ou « envoie un message à Karim ».")
    }

    private fun majInterrupteurMot() {
        val on = prefs.getBoolean("motMagique", false)
        interrupteurMot?.text = if (on) "✅ Mot magique « Griot » activé (touche pour couper)"
        else "Mot magique « Griot » : désactivé (touche pour l'activer)"
    }

    private fun basculerMot() {
        if (prefs.getBoolean("motMagique", false)) {
            EcouteService.arreter(this); majInterrupteurMot(); return
        }
        val manque = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) manque += Manifest.permission.RECORD_AUDIO
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) manque += Manifest.permission.POST_NOTIFICATIONS
        if (manque.isNotEmpty()) { requestPermissions(manque.toTypedArray(), PERM_MOT); return }
        activerMot()
    }

    private fun activerMot() {
        EcouteService.demarrer(this)
        EcouteService.pause(this, true)
        majInterrupteurMot()
        info("Ferme ou verrouille le téléphone puis dis « Griot ». La première fois, il télécharge la voix (40 Mo).")
    }

    override fun onResume() {
        super.onResume()
        majMessages()
        if (Sentinelle.active(this)) Sentinelle.planifier(this)
        if (ongletActuel == 2) majSentinelle()
        if (ongletActuel == 0) majAccueil()
        // Nouvelle version sur GitHub ? Dembux propose de l'installer lui-même.
        if (token != null) MiseAJour.verifier(this)
        // Rappels, tâches programmées et alertes de Zaraki.
        if (token != null) Thread { Notifs.relever(applicationContext) }.start()
        // L'appli ouverte utilise le micro : le guet de « Griot » attend qu'on la quitte.
        if (prefs.getBoolean("motMagique", false) && token != null) {
            EcouteService.pause(this, true)
        }
    }

    override fun onPause() {
        conversation = false
        reco?.cancel()
        EcouteService.pause(this, false)
        super.onPause()
    }

    private fun envoyerSaisie() {
        val t = saisie.text.toString().trim()
        if (t.isEmpty()) return
        saisie.setText("")
        envoyer(t)
    }

    /* ---------------- Voix ---------------- */

    private fun ecouter() {
        if (enAttente) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), PERM_MICRO)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            statut.text = "La reconnaissance vocale n'est pas disponible. Installe ou active l'appli Google."
            return
        }
        tts?.stop()
        if (reco == null) {
            reco = SpeechRecognizer.createSpeechRecognizer(this).apply { setRecognitionListener(ecouteur) }
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        enEcoute = true
        majMicro()
        statut.text = "Je t'écoute…"
        reco?.startListening(i)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERM_CONTACTS) {
            val act = Actions.enAttente
            Actions.enAttente = null
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && act != null) lancerAction(act)
            else statut.text = "Sans accès aux contacts, donne-moi directement le numéro."
            return
        }
        if (requestCode == PERM_SENTINELLE) { activerSentinelle(); return }
        if (requestCode == PERM_MESSAGES) {
            if (PERMS_MESSAGES.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) activerMessages()
            else {
                // Le téléphone refuse (paramètre restreint) : on ouvre directement la page de Dembux dans les réglages.
                info("Ton téléphone bloque les SMS. Touche ⋮ en haut à droite > « Autoriser les paramètres restreints », puis Autorisations > SMS > Autoriser.")
                try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
            }
            majMessages()
            return
        }
        if (requestCode == PERM_MOT) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) activerMot()
            else info("Autorise le micro pour utiliser le mot magique.")
            return
        }
        if (requestCode == PERM_MICRO) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) ecouter()
            else statut.text = "Autorise le micro pour parler à Dembux (Réglages > Applis > Dembux)."
        }
    }

    private val ecouteur = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            micro.niveauVoix(rmsdB)
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { statut.text = "…" }
        override fun onPartialResults(partialResults: Bundle?) {
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                ?.takeIf { it.isNotBlank() }?.let { statut.text = it }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onResults(results: Bundle?) {
            finEcoute()
            val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
            if (t.isNullOrEmpty()) { if (conversation) relancer() else statut.text = "Je n'ai rien entendu. Réessaie." }
            else if (Voix.estDodo(t)) endormir(true)
            else envoyer(t)
        }
        override fun onError(error: Int) {
            finEcoute()
            // En conversation, un silence ne coupe pas Griot : il continue d'écouter.
            if (conversation && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) { relancer(); return }
            if (error == SpeechRecognizer.ERROR_CLIENT && !conversation) return
            conversation = false
            statut.text = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Je n'ai rien entendu. Réessaie."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Pas de réseau pour la reconnaissance vocale."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Autorise le micro pour parler à Dembux."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Le micro est occupé, réessaie."
                else -> "Souci avec le micro (code $error). Réessaie."
            }
        }
    }

    private fun relancer() {
        statut.text = "Je t'écoute toujours… Dis « endors-toi » pour couper le micro."
        micro.postDelayed({ if (conversation && !enEcoute && !enAttente) ecouter() }, 400)
    }

    /** « Endors-toi » : Griot coupe le micro jusqu'à ce qu'on retouche la sphère. */
    private fun endormir(direAuRevoir: Boolean) {
        conversation = false
        if (enEcoute) { reco?.cancel(); finEcoute() }
        statut.text = "Zaraki dort. Touche la sphère pour le réveiller."
        micro.etat = Sphere.Etat.DORT
        if (direAuRevoir) parler("D'accord, je m'endors.", "dodo")
    }

    private fun finEcoute() {
        enEcoute = false
        majMicro()
    }

    private fun majMicro() {
        micro.etat = when {
            enEcoute -> Sphere.Etat.ECOUTE
            enAttente -> Sphere.Etat.REFLEXION
            else -> Sphere.Etat.REPOS
        }
    }

    private fun parler(t: String, id: String = "dembux") {
        if (!ttsPret) return
        val propre = t.replace(Regex("[*#_`>]"), "").replace(Regex("\\s+"), " ").trim()
        // Un peu plus rapide que la voix par défaut ; suit la « Vitesse de lecture » des Réglages si elle a été changée.
        tts?.setSpeechRate(prefs.getFloat("vitesse", 1.15f))
        if (::micro.isInitialized) micro.etat = Sphere.Etat.PAROLE
        tts?.speak(propre, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    /* ---------------- Conversation ---------------- */

    private fun envoyer(question: String) {
        val t = token ?: return ecranCode()
        if (chat.isEmpty()) fil.removeAllViews()
        val m = Message("user", question)
        chat.add(m); bulle(m)
        enAttente = true
        majMicro()
        statut.text = "Griot réfléchit…"
        Thread {
            // Messages (lire, répondre, envoyer) : gérés sur le téléphone, sans passer par le cerveau.
            val local = try { Sentinelle.vocal(this, question) ?: Messagerie.traiter(this, question) } catch (e: Exception) { null }
            if (local != null) {
                runOnUiThread {
                    enAttente = false
                    majMicro()
                    val r = Message("assistant", local)
                    chat.add(r); bulle(r)
                    statut.text = if (conversation) "Je t'écoute après ma réponse… (« endors-toi » pour couper)" else "Touche la sphère et parle"
                    parler(local)
                }
                return@Thread
            }
            try {
                val perso = prefs.getString("consigne", "") ?: ""
                val consigne = (Actions.CONSIGNE + if (perso.isNotBlank()) "\n$perso" else "").take(600)
                // ZARAKI répond d'abord, actions sur le téléphone comprises (contrôlées par Sentinel) ; Dembux sert de secours.
                val brut = Api.zaraki(t, question) ?: Api.discuter(t, chat, consigne)
                val (rep, action) = Actions.extraire(brut)
                runOnUiThread {
                    enAttente = false
                    majMicro()
                    val texteRep = rep.ifEmpty { "C'est fait." }
                    val r = Message("assistant", texteRep)
                    chat.add(r); bulle(r)
                    statut.text = if (conversation) "Je t'écoute après ma réponse… (« endors-toi » pour couper)" else "Touche la sphère et parle"
                    parler(texteRep)
                    if (action != null) lancerAction(action)
                }
            } catch (e: ErreurDembux) {
                runOnUiThread {
                    enAttente = false
                    majMicro()
                    chat.removeAt(chat.lastIndex)
                    if (e.nonAutorise) { token = null; ecranCode(e.message) }
                    else { statut.text = e.message; parler(e.message ?: "") }
                }
            } catch (e: Exception) {
                runOnUiThread { enAttente = false; conversation = false; majMicro(); chat.removeAt(chat.lastIndex); statut.text = "Erreur : ${e.message}" }
            }
        }.start()
    }

    private fun lancerAction(action: org.json.JSONObject) {
        val err = Actions.executer(this, action) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), PERM_CONTACTS)
        }
        if (err != null) { statut.text = err; parler(err) }
    }

    private fun bulle(m: Message) {
        val moi = m.role == "user"
        val v = texte(m.content, 16f, false, if (moi) R.color.fond else R.color.texte).apply {
            setTextIsSelectable(true)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = hud(coupe = 10f)?.mutate()?.also { if (moi) it.setTint(getColor(R.color.accent)) }
        }
        val lp = LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = dp(8)
            gravity = if (moi) Gravity.END else Gravity.START
            if (moi) marginStart = dp(48) else marginEnd = dp(24)
        }
        fil.addView(v, lp)
        defile.post { defile.fullScroll(View.FOCUS_DOWN) }
    }

    /* ---------------- Petits outils ---------------- */

    private fun colonne() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun texte(t: String, taille: Float, gras: Boolean, couleur: Int) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, taille)
        setTextColor(getColor(couleur))
        if (gras) typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
