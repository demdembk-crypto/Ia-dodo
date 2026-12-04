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
        if (intent.getBooleanExtra(EXTRA_ECOUTER, false) && token != null && ::micro.isInitialized) { montrer(0); conversation = true; ecouter() }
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
            background = getDrawable(R.drawable.carte); setPadding(dp(16), dp(14), dp(16), dp(14))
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
            background = getDrawable(R.drawable.carte); setPadding(dp(14), dp(12), dp(14), dp(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEND) { envoyerSaisie(); true } else false }
        }
        ligne.addView(saisie, LinearLayout.LayoutParams(0, -2, 1f))
        ligne.addView(Button(this).apply { text = "Envoyer"; setOnClickListener { envoyerSaisie() } },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        racine.addView(ligne)

        // --- Onglets Courses et Suivi : les pages du site, déjà connectées ---
        web = creerWeb()
        reglages = ecranReglages()

        val contenu = FrameLayout(this)
        contenu.addView(web, FrameLayout.LayoutParams(-1, -1))
        contenu.addView(reglages, FrameLayout.LayoutParams(-1, -1))
        contenu.addView(racine, FrameLayout.LayoutParams(-1, -1))
        vueParler = racine

        val barre = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(getColor(R.color.carte))
        }
        onglets.clear()
        listOf("Zaraki", "Courses", "Suivi", "Réglages").forEachIndexed { i, titre ->
            val b = ongletBouton(titre) { montrer(i) }
            onglets += b
            barre.addView(b, LinearLayout.LayoutParams(0, dp(56), 1f))
        }

        val ecran = colonne()
        ecran.addView(contenu, LinearLayout.LayoutParams(-1, 0, 1f))
        ecran.addView(barre, LinearLayout.LayoutParams(-1, -2))
        setContentView(ecran)

        // À l'ouverture, on arrive toujours directement sur Zaraki et sa sphère.
        montrer(0)

        if (ecouterAuDemarrage) { ecouterAuDemarrage = false; conversation = true; micro.post { ecouter() } }
    }

    private var web: WebView? = null
    private var vueParler: View? = null
    private var reglages: View? = null
    private val onglets = mutableListOf<TextView>()
    private var pageWeb = ""

    private fun ongletBouton(titre: String, action: () -> Unit) = texte(titre, 14f, true, R.color.gris).apply {
        gravity = Gravity.CENTER
        setOnClickListener { action() }
    }

    /** 0 = Zaraki (sphère), 1 = Courses (toutes les courses), 2 = Suivi (quinté & suivi), 3 = Réglages. */
    private fun montrer(i: Int) {
        vueParler?.visibility = if (i == 0) View.VISIBLE else View.GONE
        web?.visibility = if (i == 1 || i == 2) View.VISIBLE else View.GONE
        reglages?.visibility = if (i == 3) View.VISIBLE else View.GONE
        onglets.forEachIndexed { k, b -> b.setTextColor(getColor(if (k == i) R.color.accent else R.color.gris)) }
        val url = when (i) { 1 -> BuildConfig.SERVEUR + "/courses"; 2 -> BuildConfig.SERVEUR + "/"; else -> null }
        if (url != null && url != pageWeb) { pageWeb = url; web?.loadUrl(url) }
        if (i == 3) { majInterrupteurMot(); majMessages() }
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
            v.background = getDrawable(R.drawable.carte)
            v.setOnClickListener { action() }
            col.addView(v, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
        interrupteurMot = texte("", 15f, true, R.color.accent)
        ligneReglage(interrupteurMot!!) { basculerMot() }
        boutonMessages = texte("", 15f, true, R.color.accent)
        ligneReglage(boutonMessages!!) { activerMessages() }
        ligneReglage(texte("Voix et consignes de Zaraki (onglet Réglages du site)", 15f, false, R.color.texte)) {
            montrer(2)
        }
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
        // Nouvelle version sur GitHub ? Dembux propose de l'installer lui-même.
        if (token != null) MiseAJour.verifier(this)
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
        if (requestCode == PERM_MESSAGES) {
            if (PERMS_MESSAGES.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) activerMessages()
            else info("Sans ces autorisations, Griot ne peut pas lire ni envoyer tes SMS.")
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
            val local = try { Messagerie.traiter(this, question) } catch (e: Exception) { null }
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
                // ZARAKI répond d'abord (comme Griot) ; les actions sur le téléphone et le secours passent par Dembux.
                val brut = (if (Actions.estAction(question)) null else Api.zaraki(t, question))
                    ?: Api.discuter(t, chat, consigne)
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
            background = getDrawable(R.drawable.carte)?.mutate()?.also { if (moi) it.setTint(getColor(R.color.accent)) }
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
