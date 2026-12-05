package com.mbaku.app

import android.Manifest
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * L'écran de Mbaku. Tout se fait à la voix : l'écran montre seulement ce que fait Mbaku
 * (l'orbe), ce qu'il a entendu et ce qu'il répond. Toucher l'orbe = lui parler sans dire « Mbaku ».
 */
class MainActivity : Activity() {

    private val dp by lazy { resources.displayMetrics.density }
    private val principal = Handler(Looper.getMainLooper())
    private lateinit var orbe: Orbe
    private lateinit var phase: TextView
    private lateinit var detail: TextView
    private lateinit var entendu: TextView
    private lateinit var reponse: TextView
    private lateinit var date: TextView
    private lateinit var puceConcentration: TextView
    private lateinit var puceMessages: TextView
    private lateinit var puceInternet: TextView
    private lateinit var reglages: LinearLayout
    private lateinit var comptes: TextView
    private var etatComptes: Map<String, Cerveau.Compte>? = null

    private val OR = Color.rgb(242, 196, 109)
    private val OR_CLAIR = Color.rgb(255, 236, 190)
    private val GRIS = Color.rgb(150, 142, 175)

    private val maj: () -> Unit = { rafraichir() }
    private val horloge = object : Runnable {
        override fun run() { rafraichirPuces(); date.text = dateDuJour(); principal.postDelayed(this, 15_000) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN

        val racine = FrameLayout(this)
        orbe = Orbe(this)
        racine.addView(orbe, FrameLayout.LayoutParams(-1, -1))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(24), px(44), px(24), px(28))
        }

        // En-tête : nom espacé en or + date.
        col.addView(texte("M B A K U", 15f, OR, gras = true).apply { letterSpacing = 0.35f })
        date = texte(dateDuJour(), 12f, GRIS).apply { setPadding(0, px(4), 0, 0) }
        col.addView(date)
        comptes = texte("", 12f, GRIS).apply { setPadding(0, px(8), 0, 0); letterSpacing = 0.05f }
        col.addView(comptes)

        // Espace pour l'orbe (dessinée derrière).
        col.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1.15f))

        phase = texte("", 22f, OR_CLAIR, police = "sans-serif-light").apply { letterSpacing = 0.04f }
        col.addView(phase)
        detail = texte("", 13f, GRIS).apply { setPadding(0, px(4), 0, 0) }
        col.addView(detail)

        // Conversation : ce que tu as dit, puis la réponse.
        entendu = texte("", 15f, GRIS, police = "sans-serif").apply {
            setTypeface(typeface, Typeface.ITALIC); setPadding(0, px(18), 0, 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(entendu)
        reponse = texte("", 19f, Color.WHITE, police = "sans-serif-light").apply {
            setPadding(px(4), px(10), px(4), 0); setLineSpacing(0f, 1.15f); maxLines = 7; ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(reponse)
        col.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))

        // Réglages (seulement si une autorisation manque).
        reglages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = verre(18f, 0x22FFFFFF, 0x33F2C46D)
            setPadding(px(16), px(12), px(16), px(12))
        }
        col.addView(reglages, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14) })

        // Puces d'état.
        val puces = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        puceConcentration = puce("◎  Concentration")
        puceMessages = puce("✉  Messages")
        puceInternet = puce("◍  Internet")
        listOf(puceConcentration, puceMessages, puceInternet).forEachIndexed { i, p ->
            puces.addView(p, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = px(8) })
        }
        col.addView(puces, LinearLayout.LayoutParams(-1, -2))
        col.addView(texte("Touche l'orbe ou dis « Mbaku »", 11f, Color.argb(120, 200, 190, 230)).apply { setPadding(0, px(12), 0, 0) })

        racine.addView(col, FrameLayout.LayoutParams(-1, -1))
        setContentView(racine)

        // Toucher l'orbe = parler.
        racine.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_UP && orbe.touche(e.x, e.y)) { parler(); true } else e.action == MotionEvent.ACTION_DOWN
        }

        // Apparition en douceur.
        col.alpha = 0f
        ObjectAnimator.ofFloat(col, View.ALPHA, 0f, 1f).setDuration(900).start()
    }

    override fun onResume() {
        super.onResume()
        Etat.abonner(maj)
        principal.post(horloge)
        construireReglages()
        Thread {
            val c = Cerveau.comptes(this)
            principal.post { etatComptes = c; afficherComptes(); construireReglages() }
        }.start()
        val manquantes = permissionsDeBase().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (manquantes.isNotEmpty()) requestPermissions(manquantes.toTypedArray(), 1)
        else demarrerEcoute()
    }

    override fun onPause() {
        super.onPause()
        Etat.desabonner(maj)
        principal.removeCallbacks(horloge)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == "android.intent.action.VOICE_COMMAND") parler()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        construireReglages()
        demarrerEcoute()
    }

    private fun permissionsDeBase(): List<String> {
        val l = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)
        if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
        return l
    }

    private fun demarrerEcoute() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Etat.phase(Phase.ERREUR, "J'ai besoin du micro pour t'entendre")
            return
        }
        if (!EcouteService.actif) {
            try { EcouteService.demarrer(this) } catch (_: Exception) {}
            if (intent?.action == "android.intent.action.VOICE_COMMAND") principal.postDelayed({ parler() }, 600)
        }
    }

    private fun parler() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        try { EcouteService.parler(this) } catch (_: Exception) {}
    }

    /* ---------------- Affichage ---------------- */

    private fun rafraichir() {
        val p = Etat.phase
        phase.text = p.libelle
        phase.setTextColor(if (p == Phase.ERREUR) Color.rgb(255, 140, 140) else OR_CLAIR)
        detail.text = Etat.detail
        detail.visibility = if (Etat.detail.isEmpty()) View.GONE else View.VISIBLE
        entendu.text = if (Etat.entendu.isEmpty()) "" else "« ${Etat.entendu} »"
        reponse.text = Etat.reponse
        puceInternet.alpha = if (p == Phase.RECHERCHE) 1f else 0.75f
        puceInternet.background = if (p == Phase.RECHERCHE) verre(20f, 0x337C5CFF, 0xAA7C5CFF.toInt()) else verre(20f, 0x18FFFFFF, 0x22FFFFFF)
        rafraichirPuces()
    }

    private fun rafraichirPuces() {
        if (Concentration.active) {
            puceConcentration.text = "◎  ${Concentration.minutesRestantes} min"
            puceConcentration.setTextColor(OR_CLAIR)
            puceConcentration.background = verre(20f, 0x33F2C46D, 0xAAF2C46D.toInt())
        } else {
            puceConcentration.text = "◎  Concentration"
            puceConcentration.setTextColor(Color.argb(210, 235, 228, 250))
            puceConcentration.background = verre(20f, 0x18FFFFFF, 0x22FFFFFF)
        }
        val nonLus = synchronized(MessagesEcoute.recus) { MessagesEcoute.recus.count { !it.lu } }
        puceMessages.text = if (nonLus > 0) "✉  $nonLus nouveau${if (nonLus > 1) "x" else ""}" else "✉  Messages"
        puceMessages.setTextColor(if (nonLus > 0) OR_CLAIR else Color.argb(210, 235, 228, 250))
    }

    private fun afficherComptes() {
        val c = etatComptes ?: run { comptes.text = ""; return }
        fun pastille(nom: String, k: String) = if (c[k]?.connecte == true) "● $nom" else "○ $nom"
        comptes.text = pastille("YouTube", "youtube") + "      " + pastille("TikTok", "tiktok")
        comptes.setTextColor(if (c.values.any { it.connecte }) OR else GRIS)
    }

    private fun connecter(service: String) {
        Thread {
            val (url, erreur) = Cerveau.lien(this, service)
            principal.post {
                if (url != null) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                else Etat.reponse(erreur ?: "Je n'arrive pas à préparer la connexion.")
            }
        }.start()
    }

    /** Petite carte des autorisations utiles (une fois réglées, elle disparaît). */
    private fun construireReglages() {
        reglages.removeAllViews()
        val nm = getSystemService(NotificationManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        etatComptes?.let { c ->
            if (c["youtube"]?.connecte == false) actions += "Connecter YouTube" to { connecter("youtube") }
            if (c["tiktok"]?.connecte == false) actions += "Connecter TikTok" to { connecter("tiktok") }
        }
        if (!MessagesEcoute.autorise(this)) actions += "Activer les messages WhatsApp" to {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        if (!nm.isNotificationPolicyAccessGranted) actions += "Couper les notifications en concentration" to {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        if (!pm.isIgnoringBatteryOptimizations(packageName)) actions += "M'écouter sans pause (batterie)" to {
            @SuppressLint("BatteryLife")
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            try { startActivity(i) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
        val masque = getSharedPreferences("mbaku", MODE_PRIVATE).getBoolean("reglagesMasques", false)
        if (actions.isEmpty() || masque) { reglages.visibility = View.GONE; return }
        reglages.visibility = View.VISIBLE
        reglages.addView(texte("Pour aller plus loin", 12f, OR, gras = true).apply { gravity = Gravity.START })
        for ((libelle, f) in actions) {
            reglages.addView(texte("›  $libelle", 14f, Color.WHITE).apply {
                gravity = Gravity.START; setPadding(0, px(9), 0, px(3)); setOnClickListener { f() }
            })
        }
        reglages.addView(texte("Plus tard", 12f, GRIS).apply {
            gravity = Gravity.END; setPadding(0, px(6), 0, 0)
            setOnClickListener {
                getSharedPreferences("mbaku", MODE_PRIVATE).edit().putBoolean("reglagesMasques", true).apply()
                reglages.visibility = View.GONE
            }
        })
    }

    /* ---------------- Petits outils de mise en forme ---------------- */

    private fun px(v: Int) = (v * dp).toInt()

    private fun texte(t: String, taille: Float, couleur: Int, gras: Boolean = false, police: String = "sans-serif-medium") =
        TextView(this).apply {
            text = t; textSize = taille; setTextColor(couleur); gravity = Gravity.CENTER
            typeface = Typeface.create(police, if (gras) Typeface.BOLD else Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    private fun puce(t: String) = texte(t, 12f, Color.argb(210, 235, 228, 250)).apply {
        setPadding(px(6), px(11), px(6), px(11)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        background = verre(20f, 0x18FFFFFF, 0x22FFFFFF)
    }

    /** Effet verre : fond translucide + fin liseré. */
    private fun verre(rayon: Float, fond: Int, bord: Int) = GradientDrawable().apply {
        cornerRadius = rayon * dp; setColor(fond); setStroke((1 * dp).toInt().coerceAtLeast(1), bord)
    }

    private fun dateDuJour(): String =
        SimpleDateFormat("EEEE d MMMM · HH:mm", Locale.FRANCE).format(Date()).replaceFirstChar { it.uppercase() }
}
