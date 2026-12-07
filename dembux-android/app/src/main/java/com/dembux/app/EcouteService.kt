package com.dembux.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Mot magique « Griot » : Dembux écoute en continu (même écran verrouillé) grâce à Vosk,
 * qui reconnaît le mot directement sur le téléphone, sans internet ni clé.
 * Quand il entend « Griot », il répond « Oui ? », écoute la question, l'envoie au serveur
 * et lit la réponse à voix haute, puis se remet à guetter le mot.
 */
class EcouteService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val MOT = "griot"
        /**
         * Plus sensible : Vosk entend souvent « Griot » sous une forme voisine.
         * Les variantes inconnues du modèle français sont simplement ignorées par Vosk.
         */
        val VARIANTES = listOf("griot", "griots")
        private val GRAMMAIRE = (VARIANTES + "[unk]").joinToString(", ", "[", "]") { "\"$it\"" }
        private const val CANAL = "dembux_ecoute"
        private const val NOTIF = 7
        private const val ARRET = "arret"
        private const val PAUSE = "pause"
        private const val REPRISE = "reprise"
        private const val MODELE_URL = "https://alphacephei.com/vosk/models/vosk-model-small-fr-0.22.zip"

        @Volatile var actif = false
            private set

        fun demarrer(c: Context) {
            c.getSharedPreferences("dembux", MODE_PRIVATE).edit().putBoolean("motMagique", true).apply()
            val i = Intent(c, EcouteService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        /** L'appli ouverte utilise le micro elle-même : le guet se met en pause, puis reprend. */
        fun pause(c: Context, oui: Boolean) {
            if (!c.getSharedPreferences("dembux", MODE_PRIVATE).getBoolean("motMagique", false)) return
            try { c.startService(Intent(c, EcouteService::class.java).setAction(if (oui) PAUSE else REPRISE)) } catch (_: Exception) {}
        }

        fun arreter(c: Context) {
            c.getSharedPreferences("dembux", MODE_PRIVATE).edit().putBoolean("motMagique", false).apply()
            c.stopService(Intent(c, EcouteService::class.java))
        }
    }

    private val prefs by lazy { getSharedPreferences("dembux", MODE_PRIVATE) }
    private val principal = Handler(Looper.getMainLooper())
    private var modele: Model? = null
    private var guetteur: SpeechService? = null
    private var reco: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsPret = false
    private var verrou: PowerManager.WakeLock? = null
    private var occupe = false
    private var enPause = false
    private var chargement = false
    /** Après « Griot », la conversation continue sans redire le mot, jusqu'à « endors-toi ». */
    private var enConversation = false
    private val historique = mutableListOf<Message>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        actif = true
        tts = TextToSpeech(this, this)
        verrou = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dembux:ecoute").apply { setReferenceCounted(false); acquire() }
        principal.postDelayed(releve, 20_000)
    }

    /** Toutes les minutes, tant que Griot écoute : rappels et tâches programmées de Zaraki. */
    private val releve: Runnable = object : Runnable {
        override fun run() {
            if (!actif) return
            Thread { Notifs.relever(applicationContext) }.start()
            principal.postDelayed(this, 60_000)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ARRET -> { arreter(this); return START_NOT_STICKY }
            PAUSE -> { enPause = true; enConversation = false; reco?.cancel(); arreterGuet() }
            REPRISE -> enPause = false
        }
        // Sans micro autorisé, Android 14 tue l'appli au démarrage du service : on s'arrête proprement.
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            stopSelf(); return START_NOT_STICKY
        }
        if (!premierPlan(if (enPause) "En pause pendant que l'appli est ouverte" else "Préparation du mot magique…")) {
            return START_NOT_STICKY
        }
        if (modele == null) {
            if (!chargement) { chargement = true; Thread { chargerModele() }.start() }
        } else if (!enPause && !occupe) guetter()
        return START_STICKY
    }

    override fun onDestroy() {
        actif = false
        principal.removeCallbacks(releve)
        arreterGuet()
        reco?.destroy(); reco = null
        tts?.shutdown()
        modele?.close()
        verrou?.release()
        super.onDestroy()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.let { Voix.homme(it) }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { principal.post { apresParole(id) } }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { principal.post { apresParole(id) } }
            })
            ttsPret = true
        }
    }

    /* ---------------- Notification (obligatoire pour écouter en continu) ---------------- */

    /**
     * Android 14 n'autorise startForeground(micro) que quand l'appli est au premier plan.
     * On l'appelle donc UNE seule fois ; ensuite on met juste la notification à jour.
     * (Avant : appelé à chaque changement de texte, même appli fermée → plantage en boucle.)
     */
    private var auPremierPlan = false

    private fun premierPlan(texte: String): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CANAL) == null) {
            nm.createNotificationChannel(NotificationChannel(CANAL, "Mot magique Dembux", NotificationManager.IMPORTANCE_LOW))
        }
        val ouvrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, EcouteService::class.java).setAction(ARRET), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Dembux")
            .setContentText(texte)
            .setContentIntent(ouvrir)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_mic), "Arrêter", stop).build())
            .build()
        if (auPremierPlan) { nm.notify(NOTIF, n); return true }
        return try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIF, n)
            auPremierPlan = true
            true
        } catch (e: Exception) {
            // Démarré en arrière-plan (ex. relance auto par Android) : interdit, on s'arrête sans planter.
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
                principal.post { premierPlan("Téléchargement de la voix (40 Mo, une seule fois)…") }
                dossier.deleteRecursively(); dossier.mkdirs()
                val c = URL(MODELE_URL).openConnection() as HttpURLConnection
                c.connectTimeout = 20_000; c.readTimeout = 60_000
                ZipInputStream(c.inputStream.buffered()).use { zip ->
                    while (true) {
                        val e = zip.nextEntry ?: break
                        // On retire le premier dossier de l'archive (vosk-model-small-fr-0.22/…).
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
            principal.post { guetter() }
        } catch (e: Exception) {
            chargement = false
            principal.post { premierPlan("Mot magique indisponible : ${e.message}. Vérifie internet puis relance.") }
        }
    }

    /* ---------------- 1. Guetter « Griot » ---------------- */

    private fun guetter() {
        val m = modele ?: return
        occupe = false
        if (enPause) { premierPlan("En pause pendant que l'appli est ouverte"); return }
        try {
            arreterGuet()
            val r = Recognizer(m, 16000f, GRAMMAIRE)
            guetteur = SpeechService(r, 16000f).also { it.startListening(guetteurListener) }
            premierPlan("Dis « Griot » pour me parler")
        } catch (e: Exception) {
            premierPlan("Micro indisponible : ${e.message}")
        }
    }

    /**
     * Toujours stop() AVANT shutdown() : shutdown() seul libère le micro pendant que le fil de Vosk
     * continue de le lire → « error reading audio buffer » → Dembux s'arrête juste après une réponse.
     */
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
        override fun onError(exception: Exception?) { principal.postDelayed({ guetter() }, 2000) }
        override fun onTimeout() { principal.post { guetter() } }
    }

    private fun verifier(json: String?, cle: String) {
        if (occupe || json == null) return
        val t = try { JSONObject(json).optString(cle) } catch (e: Exception) { "" }
        if (t.split(' ').none { it in VARIANTES }) return
        occupe = true
        enConversation = true
        principal.post {
            arreterGuet()
            dire("Griot à ton service", "oui")
        }
    }

    /* ---------------- 2. Écouter la question ---------------- */

    private fun ecouterQuestion() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { dire("La reconnaissance vocale n'est pas disponible.", "dodo"); return }
        reco?.destroy()
        reco = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { premierPlan("Je t'écoute…") }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onResults(results: Bundle?) {
                    val q = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                    when {
                        q.isNullOrEmpty() -> continuer()
                        Voix.estDodo(q) -> dire("D'accord, je m'endors. Dis Griot pour me réveiller.", "dodo")
                        else -> repondre(q)
                    }
                }
                // Un silence ne coupe pas la conversation : il réécoute.
                override fun onError(error: Int) {
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) continuer()
                    else { enConversation = false; guetter() }
                }
            })
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
        reco?.startListening(i)
    }

    private fun continuer() {
        if (!actif) return
        if (enPause || !enConversation) { guetter(); return }
        premierPlan("Je t'écoute toujours… Dis « endors-toi » pour couper.")
        principal.postDelayed({ if (actif && enConversation && !enPause) ecouterQuestion() else guetter() }, 400)
    }

    /* ---------------- 3. Demander à Dembux et lire la réponse ---------------- */

    private fun repondre(question: String) {
        // Messages (lire, répondre, envoyer) : gérés sur le téléphone, sans passer par le cerveau.
        premierPlan("Griot réfléchit…")
        Thread {
            val local = try { Sentinelle.vocal(this, question) ?: Messagerie.traiter(this, question) } catch (e: Exception) { null }
            principal.post { if (local != null) dire(local, "fin") else repondreCerveau(question) }
        }.start()
    }

    private fun repondreCerveau(question: String) {
        val token = prefs.getString("token", null)
        if (token == null) { dire("Ouvre l'appli Dembux et tape ton code d'abord.", "dodo"); return }
        historique.add(Message("user", question))
        while (historique.size > 8) historique.removeAt(0)
        Thread {
            val texte = try {
                val perso = prefs.getString("consigne", "") ?: ""
                val consigne = ("Réponds en quelques phrases courtes, elles seront lues à voix haute." +
                    if (perso.isNotBlank()) "\n$perso" else "").take(600)
                // ZARAKI d'abord ; s'il ne répond pas, le serveur Dembux habituel prend le relais.
                val brut = Api.zaraki(token, question) ?: Api.discuter(token, historique, consigne)
                val (rep, _) = Actions.extraire(brut)
                rep.ifEmpty { "C'est noté." }.also { historique.add(Message("assistant", it)) }
            } catch (e: Exception) {
                historique.removeAt(historique.lastIndex)
                e.message ?: "Je n'arrive pas à joindre Dembux."
            }
            principal.post { dire(texte, "fin") }
        }.start()
    }

    private fun dire(t: String, id: String) {
        val propre = t.replace(Regex("[*#_`>]"), "").replace(Regex("\\s+"), " ").trim()
        if (!ttsPret) { apresParole(id); return }
        tts?.setSpeechRate(prefs.getFloat("vitesse", 1.15f))
        tts?.speak(propre, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    private fun apresParole(id: String?) {
        if (!actif) return
        when {
            id == "oui" -> ecouterQuestion()
            id == "fin" && enConversation && !enPause -> ecouterQuestion()
            else -> { enConversation = false; guetter() }
        }
    }
}
