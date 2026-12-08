package com.mbaku.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Le cœur de Mbaku, 100 % vocal :
 *  1. guette le mot « Mbaku » en continu (Vosk, sur le téléphone, même écran verrouillé) ;
 *  2. répond « Oui ? », écoute ta demande, la traite (concentration et messages sur le téléphone,
 *     le reste par le cerveau en ligne) et lit la réponse ;
 *  3. reste à l'écoute pour la suite, puis se rendort après 30 secondes de silence ou « endors-toi ».
 */
class EcouteService : Service(), TextToSpeech.OnInitListener {

    companion object {
        /**
         * « Mbaku » n'existe pas dans le dictionnaire français de Vosk : il l'entend comme « bakou ».
         * Les variantes inconnues du modèle sont simplement ignorées.
         */
        val VARIANTES = listOf("mbaku", "bakou", "baku", "makou", "bacou")
        private val GRAMMAIRE = (VARIANTES + "[unk]").joinToString(", ", "[", "]") { "\"$it\"" }
        private const val CANAL = "mbaku_ecoute"
        private const val NOTIF = 11
        private const val ARRET = "arret"
        private const val PARLER = "parler"
        private const val SILENCE_MAX = 30_000L
        private const val MODELE_URL = "https://alphacephei.com/vosk/models/vosk-model-small-fr-0.22.zip"

        @Volatile var actif = false
            private set

        fun demarrer(c: Context) {
            val i = Intent(c, EcouteService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        /** Touche sur l'orbe : Mbaku t'écoute tout de suite, sans mot d'éveil. */
        /** Écoute permanente du mot « Mbaku » (bouton sur l'écran d'accueil). */
        fun ecouteContinue(c: Context) = c.getSharedPreferences("mbaku", Context.MODE_PRIVATE).getBoolean("ecouteContinue", true)

        fun arreter(c: Context) { c.stopService(Intent(c, EcouteService::class.java)) }

        fun parler(c: Context) {
            val i = Intent(c, EcouteService::class.java).setAction(PARLER)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
    }

    private val principal = Handler(Looper.getMainLooper())
    private var modele: Model? = null
    private var guetteur: SpeechService? = null
    private var reco: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsPret = false
    private var verrou: PowerManager.WakeLock? = null
    private var occupe = false
    private var chargement = false
    private var enConversation = false
    private var derniereParole = 0L
    private var parlerDesQuePret = false
    private val enAttente = ArrayDeque<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    /* ---------------- Pas de bip : conversation naturelle ---------------- */

    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private var sourdine = false

    /**
     * La reconnaissance vocale de Google fait « bip » à chaque écoute. On coupe le son le temps
     * qu'elle démarre et qu'elle écoute, puis on le remet avant que Mbaku parle.
     */
    private fun couperBip(oui: Boolean) {
        if (oui == sourdine) return
        sourdine = oui
        for (flux in listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)) {
            try { audio.adjustStreamVolume(flux, if (oui) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        actif = true
        tts = TextToSpeech(this, this)
        Tournage.surDebut = { principal.post { if (actif && !occupe) guetter() } }
        principal.postDelayed(releveAnnonces, 20_000)
        principal.postDelayed(surveillanceMicro, 3_000)
        verrou = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mbaku:ecoute").apply { setReferenceCounted(false); acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ARRET) { stopSelf(); return START_NOT_STICKY }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Etat.phase(Phase.ERREUR, "Autorise le micro pour que je t'entende")
            stopSelf(); return START_NOT_STICKY
        }
        if (!premierPlan("Je me prépare…")) return START_NOT_STICKY
        if (intent?.action == PARLER) {
            if (occupe && enConversation) return START_STICKY
            if (ttsPret) { occupe = true; enConversation = true; arreterGuet(); ecouterDemande() }
            else parlerDesQuePret = true
        }
        if (modele == null) {
            if (!chargement) { chargement = true; Thread { chargerModele() }.start() }
        } else if (!occupe) guetter()
        return START_STICKY
    }

    /** Chaque minute : annonces du cerveau (vidéo prête ou publiée) et de Zaraki (rappels, tâches programmées, alertes). */
    private val releveAnnonces = object : Runnable {
        override fun run() {
            if (!actif) return
            Thread {
                val a = Cerveau.annonces(this@EcouteService)
                if (a.isNotEmpty()) principal.post { a.forEach { annoncer(it) } }
            }.start()
            principal.postDelayed(this, 60_000L)
        }
    }

    /* ---------------- Pause automatique pendant un appel ---------------- */

    /** true quand un appel (téléphone, WhatsApp, appel vocal avec Claude…) utilise le micro. */
    @Volatile private var enPause = false

    private fun appelEnCours(): Boolean {
        val mode = try { audio.mode } catch (_: Exception) { AudioManager.MODE_NORMAL }
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE) return true
        // Une autre appli enregistre en mode « conversation » (appels vocaux sur Internet).
        return try {
            audio.activeRecordingConfigurations.any { it.clientAudioSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION }
        } catch (_: Exception) { false }
    }

    /** Toutes les 2 secondes : Mbaku se tait et lâche le micro pendant un appel, puis reprend tout seul. */
    private val surveillanceMicro = object : Runnable {
        override fun run() {
            if (!actif) return
            val appel = appelEnCours()
            if (appel && !enPause) {
                enPause = true
                enConversation = false
                try { reco?.cancel() } catch (_: Exception) {}
                try { tts?.stop() } catch (_: Exception) {}
                arreterGuet()
                couperBip(false)
                Etat.niveau = 0f
                Etat.phase(Phase.VEILLE, "En pause pendant ton appel")
                premierPlan("En pause : un appel utilise le micro")
            } else if (!appel && enPause) {
                enPause = false
                occupe = false
                // Ce qui est arrivé pendant l'appel (vidéo prête, fin de concentration…) est dit maintenant.
                val enRetard = enAttente.removeFirstOrNull()
                if (enRetard != null) { occupe = true; dire(enRetard, "annonce") } else guetter()
            }
            principal.postDelayed(this, 2_000)
        }
    }

    override fun onDestroy() {
        principal.removeCallbacks(releveAnnonces)
        principal.removeCallbacks(surveillanceMicro)
        Tournage.surDebut = null
        couperBip(false)
        actif = false
        arreterGuet()
        reco?.destroy(); reco = null
        tts?.shutdown()
        modele?.close()
        verrou?.release()
        if (ecouteContinue(this)) Etat.phase(Phase.ERREUR, "Mbaku est arrêté. Touche l'orbe pour le relancer.")
        else Etat.phase(Phase.REPOS, "Écoute permanente coupée")
        super.onDestroy()
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        tts?.let { Voix.homme(it) }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { principal.post { apresParole(id) } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { principal.post { apresParole(id) } }
        })
        ttsPret = true
        if (parlerDesQuePret) {
            parlerDesQuePret = false
            principal.post { occupe = true; enConversation = true; arreterGuet(); ecouterDemande() }
        }
    }

    /* ---------------- Notification (obligatoire pour écouter en continu) ---------------- */

    private var auPremierPlan = false

    private fun premierPlan(texte: String): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CANAL) == null) {
            nm.createNotificationChannel(NotificationChannel(CANAL, "Mbaku à l'écoute", NotificationManager.IMPORTANCE_LOW))
        }
        val ouvrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, EcouteService::class.java).setAction(ARRET), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Mbaku")
            .setContentText(texte)
            .setContentIntent(ouvrir)
            .setOngoing(true)
            .setColor(0xFFF2C46D.toInt())
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_mic), "Arrêter", stop).build())
            .build()
        if (auPremierPlan) { nm.notify(NOTIF, n); return true }
        return try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIF, n)
            auPremierPlan = true
            true
        } catch (e: Exception) {
            stopSelf()
            false
        }
    }

    /* ---------------- Modèle Vosk (téléchargé une seule fois, ~40 Mo) ---------------- */

    private fun chargerModele() {
        try {
            val dossier = File(filesDir, "vosk-fr")
            val pret = File(dossier, "pret")
            if (!pret.exists()) {
                Etat.phase(Phase.PREPARATION, "Je télécharge ma voix (40 Mo, une seule fois)")
                principal.post { premierPlan("Téléchargement de la voix (40 Mo, une seule fois)…") }
                dossier.deleteRecursively(); dossier.mkdirs()
                val c = URL(MODELE_URL).openConnection() as HttpURLConnection
                c.connectTimeout = 20_000; c.readTimeout = 60_000
                ZipInputStream(c.inputStream.buffered()).use { zip ->
                    while (true) {
                        val e = zip.nextEntry ?: break
                        val chemin = e.name.substringAfter('/', "")
                        if (chemin.isEmpty() || chemin.contains("..")) continue
                        val f = File(dossier, chemin)
                        if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
                    }
                }
                c.disconnect()
                pret.writeText("ok")
            }
            modele = Model(dossier.absolutePath)
            chargement = false
            // Le téléphone se présente au cerveau dès le départ (une seule fois).
            Thread { Cerveau.appairer(this) }.start()
            principal.post { if (!occupe) guetter() }
        } catch (e: Exception) {
            chargement = false
            Etat.phase(Phase.ERREUR, "Je n'ai pas pu télécharger ma voix. Vérifie internet.")
            principal.post { premierPlan("Mot d'éveil indisponible : vérifie internet puis relance.") }
        }
    }

    /* ---------------- 1. Guetter « Mbaku » ---------------- */

    private fun guetter() {
        couperBip(false)
        if (enPause) return
        // Écoute permanente coupée : après la conversation, Mbaku libère le micro et s'arrête.
        if (!ecouteContinue(this)) {
            occupe = false; enConversation = false
            arreterGuet()
            Etat.phase(Phase.REPOS, "Écoute permanente coupée")
            stopSelf()
            return
        }
        val m = modele ?: return
        occupe = false
        enConversation = false
        Etat.niveau = 0f
        try {
            arreterGuet()
            val r = Recognizer(m, 16000f, GRAMMAIRE)
            guetteur = SpeechService(r, 16000f).also { it.startListening(guetteurListener) }
            Etat.phase(Phase.VEILLE)
            premierPlan("Dis « Mbaku » pour me parler")
        } catch (e: Exception) {
            Etat.phase(Phase.ERREUR, "Micro indisponible")
            premierPlan("Micro indisponible : ${e.message}")
        }
    }

    /** Toujours stop() avant shutdown(), sinon Vosk lit un micro déjà libéré. */
    private fun arreterGuet() {
        val g = guetteur ?: return
        guetteur = null
        try { g.stop() } catch (_: Exception) {}
        try { g.shutdown() } catch (_: Exception) {}
    }

    private val guetteurListener = object : org.vosk.android.RecognitionListener {
        override fun onPartialResult(hypothesis: String?) { verifier(hypothesis, "partial") }
        override fun onResult(hypothesis: String?) { verifier(hypothesis, "text") }
        override fun onFinalResult(hypothesis: String?) { verifier(hypothesis, "text") }
        override fun onError(exception: Exception?) { principal.postDelayed({ if (!occupe) guetter() }, 2000) }
        override fun onTimeout() { principal.post { if (!occupe) guetter() } }
    }

    private fun verifier(json: String?, cle: String) {
        if (occupe || json == null) return
        val t = try { JSONObject(json).optString(cle) } catch (e: Exception) { "" }
        if (t.split(' ').none { it in VARIANTES }) return
        occupe = true
        // Pendant un tournage, « Mbaku » (ou « Mbaku, stop ») arrête de filmer, sans ouvrir la conversation.
        if (Tournage.enCours) {
            enConversation = false
            principal.post { Tournage.arreter(); principal.postDelayed({ dire("C'est dans la boîte, la vidéo est dans ta galerie.", "film") }, 600) }
            return
        }
        enConversation = true
        principal.post {
            arreterGuet()
            dire("Oui ?", "oui")
        }
    }

    /* ---------------- 2. Écouter ta demande ---------------- */

    /** Erreurs passagères du micro de Google (micro pas encore libéré, service occupé…) : on réessaie au lieu de se rendormir. */
    private var essaisMicro = 0

    private fun ecouterDemande() {
        if (enPause) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { dire("La reconnaissance vocale n'est pas disponible sur ce téléphone.", "dodo"); return }
        if (derniereParole == 0L || !enConversation) derniereParole = System.currentTimeMillis()
        // Un seul écouteur réutilisé : le détruire et le recréer juste après une réponse
        // provoquait « occupé » sur beaucoup de téléphones, et Mbaku retournait en veille.
        if (reco != null) { try { reco?.cancel() } catch (_: Exception) {}; demarrerEcoute(); return }
        reco = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { Etat.phase(Phase.ECOUTE); premierPlan("Je t'écoute…") }
                override fun onBeginningOfSpeech() { derniereParole = System.currentTimeMillis() }
                override fun onRmsChanged(rmsdB: Float) { Etat.niveau = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { Etat.niveau = 0f }
                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        ?.takeIf { it.isNotBlank() }?.let { Etat.entendu(it) }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onResults(results: Bundle?) {
                    couperBip(false)
                    Etat.niveau = 0f
                    val brut = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                    val q = brut?.replace(Regex("^(m ?bak?ou|mbaku|baku)[ ,]*", RegexOption.IGNORE_CASE), "")?.trim()
                    essaisMicro = 0
                    when {
                        q.isNullOrEmpty() -> continuer()
                        Voix.estDodo(q) -> { Etat.entendu(q); dire("D'accord, je me mets en veille. Dis Mbaku quand tu as besoin de moi.", "dodo") }
                        else -> { derniereParole = System.currentTimeMillis(); Etat.entendu(q); traiter(q) }
                    }
                }
                override fun onError(error: Int) {
                    Etat.niveau = 0f
                    // Silence : on garde la sourdine pour réécouter sans bip ; sinon on remet le son.
                    val silence = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    if (!silence || !enConversation || System.currentTimeMillis() - derniereParole > SILENCE_MAX) couperBip(false)
                    if (silence) { essaisMicro = 0; continuer(); return }
                    // Micro occupé, client, audio, réseau : en conversation, on réessaie jusqu'à 4 fois.
                    if (enConversation && essaisMicro < 4 && System.currentTimeMillis() - derniereParole <= SILENCE_MAX) {
                        essaisMicro++
                        val recreer = error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            error == 11 /* ERROR_SERVER_DISCONNECTED */
                        principal.postDelayed({
                            if (!actif || !enConversation || enPause) return@postDelayed
                            if (recreer) { try { reco?.destroy() } catch (_: Exception) {}; reco = null }
                            ecouterDemande()
                        }, 400L * essaisMicro)
                        return
                    }
                    essaisMicro = 0
                    principal.postDelayed({ guetter() }, 300)
                }
            })
        }
        demarrerEcoute()
    }

    private fun demarrerEcoute() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // Laisse le temps de réfléchir avant de répondre (sans couper au premier silence).
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
        couperBip(true)
        try { reco?.startListening(i) } catch (e: Exception) {
            try { reco?.destroy() } catch (_: Exception) {}
            reco = null
            principal.postDelayed({ if (actif && enConversation) ecouterDemande() else guetter() }, 500)
        }
    }

    /** Silence : on réécoute, sauf après 30 secondes sans rien entendre → veille. */
    private fun continuer() {
        if (!actif) return
        if (!enConversation || System.currentTimeMillis() - derniereParole > SILENCE_MAX) {
            derniereParole = 0L
            guetter(); return
        }
        principal.postDelayed({ if (actif && enConversation) ecouterDemande() else guetter() }, 300)
    }

    /* ---------------- 3. Traiter et répondre ---------------- */

    private fun traiter(q: String) {
        Etat.phase(Phase.REFLEXION)
        premierPlan("Mbaku réfléchit…")
        Thread {
            // D'abord ce qui se règle sur le téléphone (rien ne part sur Internet).
            // « Mbaku, filme » : caméra arrière, puis retour à l'oreille « Mbaku » (pour entendre « Mbaku, stop »).
            val film = try { Tournage.traiter(this, q) } catch (e: Exception) { "Je n'arrive pas à lancer la caméra." }
            if (film != null) { Journal.ajouter(this, q, film); principal.post { enConversation = false; dire(film, "film") }; return@Thread }
            val local = try {
                Navigation.traiter(q)
                    ?: Concentration.traiter(this, q) { annonce -> principal.post { annoncer(annonce) } }
                    ?: Sentinelle.vocal(this, q)?.also { if (it.contains("page Sentinelle")) Etat.page(2) }
                    ?: Reseaux.traiter(this, q)
                    ?: Messagerie.traiter(this, q)
                    ?: heure(q)
            } catch (e: Exception) { null }
            if (local != null) { Journal.ajouter(this, q, local); principal.post { dire(local, "fin") }; return@Thread }
            if (Regex("(cherche|recherche|actualit|actu |info|news|météo|meteo|résultat|resultat|score|prix|qui est|c'est quoi|combien)", RegexOption.IGNORE_CASE).containsMatchIn(q)) {
                Etat.phase(Phase.RECHERCHE)
            }
            val r = Cerveau.demander(this, q)
            // Le cerveau peut demander une action sur le téléphone (ouvrir une appli, appeler, alarme…).
            val (texte, action) = Actions.extraire(r.texte)
            Journal.ajouter(this, q, texte.ifBlank { "C'est fait." }, r.liens)
            principal.post {
                val souci = action?.let { try { Actions.executer(this, it) {} } catch (e: Exception) { "Je n'ai pas pu le faire." } }
                dire(listOfNotNull(texte.ifBlank { null }, souci).joinToString(" ").ifBlank { "C'est fait." }, "fin")
            }
        }.start()
    }

    private fun heure(q: String): String? {
        val s = Concentration.simple(q)
        if (!Regex("quelle heure|l heure qu il est|on est quel jour|quel jour on est|quelle date").containsMatchIn(s)) return null
        val f = java.text.SimpleDateFormat("EEEE d MMMM, HH 'heures' mm", java.util.Locale.FRANCE)
        return "Nous sommes ${f.format(java.util.Date())}."
    }

    /** Fin de séance de concentration : annoncée même si Mbaku était en veille. */
    private fun annoncer(t: String) {
        if (occupe) { enAttente.addLast(t); return }
        occupe = true
        arreterGuet()
        dire(t, "annonce")
    }

    private fun dire(t: String, id: String) {
        couperBip(false)
        // Pendant un appel, Mbaku garde ce qu'il avait à dire pour après.
        if (enPause) { if (id == "annonce") enAttente.addLast(t); return }
        val propre = t.replace(Regex("[*#_`>]"), "").replace(Regex("\\s+"), " ").trim()
        Etat.reponse(propre)
        Etat.phase(Phase.PAROLE)
        premierPlan(propre.take(80))
        if (!ttsPret) { apresParole(id); return }
        tts?.setSpeechRate(getSharedPreferences("mbaku", MODE_PRIVATE).getFloat("vitesse", 1.1f))
        tts?.speak(propre, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    private fun apresParole(id: String?) {
        if (!actif || enPause) return
        enAttente.removeFirstOrNull()?.let { dire(it, "annonce"); return }
        when (id) {
            // Petite pause : le haut-parleur libère le son avant que le micro s'ouvre.
            "oui" -> principal.postDelayed({ if (actif && !enPause) ecouterDemande() }, 250)
            "fin" -> if (enConversation) {
                derniereParole = System.currentTimeMillis()
                essaisMicro = 0
                principal.postDelayed({ if (actif && enConversation && !enPause) ecouterDemande() else if (actif) guetter() }, 350)
            } else guetter()
            else -> guetter()
        }
    }
}
