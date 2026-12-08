package com.mbaku.app

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import java.io.File
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * « Mbaku, filme » : Mbaku filme avec la caméra ARRIÈRE (jamais celle de face), sans rien analyser.
 * « Mbaku, stop » (ou juste « Mbaku ») pendant le tournage : il arrête et range la vidéo dans la galerie (dossier Mbaku).
 * Tout se passe sur le téléphone : aucun crédit, rien n'est envoyé sur Internet.
 */
object Tournage {
    @Volatile var enCours = false
        internal set
    internal var ecran: WeakReference<FilmActivity>? = null
    /** Le service d'écoute relance l'oreille « Mbaku » une fois le tournage lancé, pour entendre « Mbaku, stop ». */
    @Volatile var surDebut: (() -> Unit)? = null

    private fun simple(s: String) = Concentration.simple(s)

    /** Commandes vocales du tournage. Renvoie la phrase à dire, ou null si ça ne concerne pas le tournage. */
    fun traiter(c: Context, q: String): String? {
        val s = simple(q)
        val arret = Regex("\\b(stop|stoppe|arrete|coupe|termine|fini|finis)\\b").containsMatchIn(s)
        if (enCours && (arret || Regex("\\b(film|camera|enregistr|tournage)").containsMatchIn(s))) {
            arreter(); return "C'est dans la boîte, la vidéo est dans ta galerie."
        }
        if (arret) return null
        if (!Regex("\\b(filme|filmer|filmes|tourne une video|enregistre une video|lance la camera|allume la camera|mode camera)\\b").containsMatchIn(s)) return null
        if (enCours) return "Je suis déjà en train de filmer. Dis « Mbaku, stop » pour arrêter."
        c.startActivity(Intent(c, FilmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Je filme avec la caméra arrière. Dis « Mbaku, stop » pour arrêter."
    }

    /** Appelé quand Mbaku entend son nom pendant le tournage, ou par « stop ». */
    fun arreter() { ecran?.get()?.let { a -> a.runOnUiThread { a.terminer() } } }
}

class FilmActivity : Activity() {

    private val principal = Handler(Looper.getMainLooper())
    private lateinit var apercu: TextureView
    private lateinit var bandeau: TextView
    private var fil: HandlerThread? = null
    private var arriere: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var enregistreur: MediaRecorder? = null
    private var fichier: ParcelFileDescriptor? = null
    private var sortie: Uri? = null
    private var debut = 0L
    private var fini = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        val dp = resources.displayMetrics.density
        apercu = TextureView(this)
        bandeau = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(150, 0, 0, 0)); setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
            text = "Préparation de la caméra…"
        }
        val bouton = TextView(this).apply {
            text = "■  Arrêter"; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(200, 200, 30, 40)); setPadding(0, (18 * dp).toInt(), 0, (18 * dp).toInt())
            setOnClickListener { terminer() }
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(apercu, FrameLayout.LayoutParams(-1, -1))
            addView(bandeau, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(bouton, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
        Tournage.ecran = WeakReference(this)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 7)
        } else attendreApercu()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) attendreApercu()
        else { bandeau.text = "Autorise la caméra pour que je puisse filmer."; principal.postDelayed({ finish() }, 3000) }
    }

    private fun attendreApercu() {
        fil = HandlerThread("mbaku-camera").also { it.start(); arriere = Handler(it.looper) }
        if (apercu.isAvailable) ouvrirCamera()
        else apercu.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = ouvrirCamera()
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    @Suppress("MissingPermission")
    private fun ouvrirCamera() {
        val cm = getSystemService(CameraManager::class.java)
        // Toujours la caméra ARRIÈRE.
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            ?: return echec("Je ne trouve pas la caméra arrière.")
        val car = cm.getCameraCharacteristics(id)
        val orientation = car.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val tailles = car.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(MediaRecorder::class.java) ?: emptyArray()
        val taille = tailles.filter { it.width <= 1920 && it.height <= 1080 && it.width * 9 == it.height * 16 }.maxByOrNull { it.width }
            ?: tailles.filter { it.width <= 1920 }.maxByOrNull { it.width * it.height } ?: Size(1280, 720)
        try {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(cd: CameraDevice) { camera = cd; demarrer(cd, taille, orientation) }
                override fun onDisconnected(cd: CameraDevice) { cd.close(); camera = null }
                override fun onError(cd: CameraDevice, error: Int) { cd.close(); camera = null; principal.post { echec("La caméra est occupée.") } }
            }, arriere)
        } catch (e: Exception) { echec("Je n'arrive pas à ouvrir la caméra.") }
    }

    private fun preparerEnregistreur(taille: Size, orientation: Int): MediaRecorder {
        val nom = "Mbaku_" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.FRANCE).format(Date()) + ".mp4"
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, nom)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Mbaku")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            sortie = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)
            fichier = contentResolver.openFileDescriptor(sortie!!, "w")
            r.setOutputFile(fichier!!.fileDescriptor)
        } else {
            val dossier = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "Mbaku").apply { mkdirs() }
            r.setOutputFile(File(dossier, nom).absolutePath)
        }
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setVideoEncodingBitRate(10_000_000)
        r.setVideoFrameRate(30)
        r.setVideoSize(taille.width, taille.height)
        r.setAudioEncodingBitRate(128_000)
        r.setAudioSamplingRate(44_100)
        r.setOrientationHint(orientation)   // l'appli est en portrait : la vidéo sort debout, prête pour TikTok
        r.setMaxDuration(10 * 60_000)       // sécurité : 10 minutes maximum
        r.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) principal.post { terminer() } }
        r.prepare()
        return r
    }

    private fun demarrer(cd: CameraDevice, taille: Size, orientation: Int) {
        try {
            val r = preparerEnregistreur(taille, orientation).also { enregistreur = it }
            val st = apercu.surfaceTexture
            if (st == null) { principal.post { echec("Écran de la caméra indisponible.") }; return }
            st.setDefaultBufferSize(taille.width, taille.height)
            val ecranSurf = Surface(st)
            @Suppress("DEPRECATION")
            cd.createCaptureSession(listOf(ecranSurf, r.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    val req = cd.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        addTarget(ecranSurf); addTarget(r.surface)
                        set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    }
                    s.setRepeatingRequest(req.build(), null, arriere)
                    // Petit délai : la voix de Mbaku (« je filme… ») ne se retrouve pas dans la vidéo.
                    principal.postDelayed({
                        if (fini) return@postDelayed
                        try { r.start(); debut = System.currentTimeMillis(); Tournage.enCours = true; chrono.run(); Tournage.surDebut?.invoke() }
                        catch (e: Exception) { echec("Je n'ai pas pu lancer l'enregistrement.") }
                    }, 2500)
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { principal.post { echec("La caméra refuse de filmer.") } }
            }, arriere)
        } catch (e: Exception) { principal.post { echec("Je n'arrive pas à préparer la vidéo.") } }
    }

    private val chrono = object : Runnable {
        override fun run() {
            if (!Tournage.enCours) return
            val s = (System.currentTimeMillis() - debut) / 1000
            bandeau.text = "●  REC  %02d:%02d   —   « Mbaku, stop » pour arrêter".format(s / 60, s % 60)
            bandeau.setTextColor(if (s % 2 == 0L) Color.rgb(255, 80, 80) else Color.WHITE)
            principal.postDelayed(this, 500)
        }
    }

    /** Arrête, range la vidéo dans la galerie (dossier Mbaku) et ferme l'écran. */
    fun terminer() {
        if (fini) return
        fini = true
        val tournait = Tournage.enCours
        Tournage.enCours = false
        principal.removeCallbacks(chrono)
        try { session?.stopRepeating() } catch (_: Exception) {}
        var ok = false
        try { if (tournait) { enregistreur?.stop(); ok = true } } catch (_: Exception) {}
        try { enregistreur?.release() } catch (_: Exception) {}
        enregistreur = null
        try { fichier?.close() } catch (_: Exception) {}
        sortie?.let { u ->
            try {
                if (ok) contentResolver.update(u, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                else contentResolver.delete(u, null, null)
            } catch (_: Exception) {}
        }
        try { session?.close() } catch (_: Exception) {}
        try { camera?.close() } catch (_: Exception) {}
        session = null; camera = null
        fil?.quitSafely()
        bandeau.setTextColor(Color.WHITE)
        bandeau.text = if (ok) "Vidéo enregistrée dans ta galerie (dossier Mbaku)." else "Tournage arrêté."
        principal.postDelayed({ finish() }, 1500)
    }

    private fun echec(t: String) {
        bandeau.text = t
        terminer()
    }

    override fun onDestroy() {
        if (!fini) terminer()
        if (Tournage.ecran?.get() === this) Tournage.ecran = null
        super.onDestroy()
    }
}
