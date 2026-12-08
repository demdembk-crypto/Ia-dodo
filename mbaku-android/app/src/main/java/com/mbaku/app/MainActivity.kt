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
 * (l'orbe et une ligne d'état). Ses réponses sont dites à voix haute, pas écrites. Toucher l'orbe = lui parler sans dire « Mbaku ».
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
    private lateinit var accueil: View
    private lateinit var boutonEcoute: TextView

    private fun majBoutonEcoute() {
        val on = EcouteService.ecouteContinue(this)
        boutonEcoute.text = if (on) "🎙  Écoute permanente : activée" else "🔇  Écoute permanente : coupée"
        boutonEcoute.setTextColor(if (on) OR_CLAIR else GRIS)
        boutonEcoute.background = if (on) verre(20f, 0x33F2C46D, 0x88F2C46D.toInt()) else verre(20f, 0x14FFFFFF, 0x33FFFFFF)
    }

    /** Coupe ou remet l'écoute du mot « Mbaku ». Coupée : le micro est libre, on touche l'orbe pour parler. */
    private fun basculerEcoute() {
        val on = !EcouteService.ecouteContinue(this)
        getSharedPreferences("mbaku", MODE_PRIVATE).edit().putBoolean("ecouteContinue", on).apply()
        if (on) { demarrerEcoute(); Etat.phase(Phase.PREPARATION) }
        else { EcouteService.arreter(this); Etat.phase(Phase.REPOS, "Écoute permanente coupée") }
        majBoutonEcoute()
    }
    private lateinit var voile: View
    private lateinit var bandeau: TextView
    private lateinit var pages: List<Page>
    private lateinit var onglets: List<TextView>
    private var pageCourante = -1

    /** Affiche une page : 0 Accueil (l'orbe), 1 Quinté, 2 Sentinelle, 3 YouTube & TikTok, 4 Toutes les courses. */
    private fun montrer(i: Int) {
        if (i == pageCourante) return
        pageCourante = i
        accueil.visibility = if (i == 0) View.VISIBLE else View.GONE
        voile.visibility = if (i == 0) View.GONE else View.VISIBLE
        bandeau.visibility = if (i == 0) View.GONE else View.VISIBLE
        pages.forEachIndexed { k, pg -> pg.vue.visibility = if (k == i - 1) View.VISIBLE else View.GONE }
        onglets.forEachIndexed { k, o ->
            o.setTextColor(if (k == i) OR_CLAIR else GRIS)
            o.background = if (k == i) verre(20f, 0x33F2C46D, 0x00000000) else null
        }
        if (i > 0) pages[i - 1].rafraichir()
    }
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
            setPadding(px(24), px(44), px(24), px(96))
        }

        // En-tête : nom espacé en or + date.
        col.addView(texte("M B A K U", 15f, OR, gras = true).apply { letterSpacing = 0.35f })
        date = texte(dateDuJour(), 12f, GRIS).apply { setPadding(0, px(4), 0, 0) }
        col.addView(date)
        comptes = texte("", 12f, GRIS)  // (l'état des comptes est sur la page Vidéos)
        // Bouton : écoute permanente du mot « Mbaku » (on/off).
        boutonEcoute = texte("", 12f, OR_CLAIR, gras = true).apply {
            setPadding(px(16), px(9), px(16), px(9))
            setOnClickListener { basculerEcoute() }
        }
        col.addView(boutonEcoute, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(10) })
        majBoutonEcoute()

        // Zone réservée à l'orbe : elle est dessinée derrière, centrée et dimensionnée sur cette zone,
        // pour qu'aucun texte ne passe jamais dessus.
        val zoneOrbe = View(this)
        col.addView(zoneOrbe, LinearLayout.LayoutParams(-1, 0, 1f))
        zoneOrbe.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (orbe.height == 0 || v.height == 0) return@addOnLayoutChangeListener
            orbe.centreY = (v.top + v.height / 2f) / orbe.height
            // Anneaux et particules vont jusqu'à ~2,2 fois le rayon du cœur.
            orbe.taille = minOf(0.17f, v.height / (4.6f * minOf(orbe.width, orbe.height)))
            orbe.invalidate()
        }

        // Une seule ligne d'état sous l'orbe : Mbaku parle, il n'écrit pas ses réponses.
        phase = texte("", 21f, OR_CLAIR, police = "sans-serif-light").apply {
            letterSpacing = 0.04f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, px(8), 0, px(2))
        }
        col.addView(phase)
        detail = texte("", 13f, GRIS).apply { setPadding(0, px(2), 0, 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        col.addView(detail)
        entendu = texte("", 1f, GRIS)
        reponse = texte("", 1f, GRIS)
        col.addView(View(this), LinearLayout.LayoutParams(-1, px(18)))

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
        puceConcentration.setOnClickListener { toucherConcentration() }
        puceMessages.setOnClickListener { toucherMessages() }
        puceInternet.setOnClickListener { toucherInternet() }
        listOf(puceConcentration, puceMessages, puceInternet).forEachIndexed { i, p ->
            puces.addView(p, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = px(8) })
        }
        col.addView(puces, LinearLayout.LayoutParams(-1, -2))

        racine.addView(col, FrameLayout.LayoutParams(-1, -1))
        accueil = col

        // Pages Quinté, Sentinelle, YouTube & TikTok : par-dessus l'orbe, assombrie.
        voile = View(this).apply { setBackgroundColor(Color.argb(215, 7, 6, 13)); visibility = View.GONE }
        racine.addView(voile, FrameLayout.LayoutParams(-1, -1))
        val ui = Ui(this)
        pages = listOf(PageQuinte(this, ui), PageSentinelle(this, ui) { requestPermissions(it, 2) }, PageReseaux(this, ui), PageCourses(this, ui), PageChat(this, ui))
        for (pg in pages) { pg.vue.visibility = View.GONE; racine.addView(pg.vue, FrameLayout.LayoutParams(-1, -1)) }

        // Bandeau vocal sur les pages : Mbaku écoute partout ; touche-le pour parler.
        bandeau = TextView(this).apply {
            textSize = 13f; setTextColor(OR_CLAIR); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER
            setPadding(px(16), px(10), px(16), px(10)); background = verre(22f, 0x337C5CFF, 0x55F2C46D)
            visibility = View.GONE; setOnClickListener { parler() }
        }
        racine.addView(bandeau, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { leftMargin = px(14); rightMargin = px(14); bottomMargin = px(84) })

        // Barre de navigation en bas.
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = verre(26f, 0xE6120C22.toInt(), 0x33F2C46D)
            setPadding(px(6), px(6), px(6), px(6))
        }
        // Onglets rangés par numéro de page ; affichés dans l'ordre Mbaku, Quinté, Courses, Chat, Sentinelle, Vidéos.
        onglets = listOf("◉\nMbaku", "🏇\nQuinté", "🛡\nSentinelle", "▶\nVidéos", "📋\nCourses", "💬\nChat").mapIndexed { i, t ->
            texte(t, 10f, GRIS, gras = true).apply {
                setPadding(0, px(6), 0, px(6)); setLineSpacing(0f, 1.1f); maxLines = 2
                setOnClickListener { Etat.page(i) }
            }
        }
        for (i in listOf(0, 1, 4, 5, 2, 3)) nav.addView(onglets[i], LinearLayout.LayoutParams(0, -2, 1f))
        racine.addView(nav, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { leftMargin = px(12); rightMargin = px(12); bottomMargin = px(14) })
        setContentView(racine)
        montrer(0)

        // Toucher l'orbe = parler.
        racine.setOnTouchListener { _, e ->
            if (pageCourante == 0 && e.action == MotionEvent.ACTION_UP && orbe.touche(e.x, e.y)) { parler(); true } else e.action == MotionEvent.ACTION_DOWN
        }

        // Apparition en douceur.
        col.alpha = 0f
        ObjectAnimator.ofFloat(col, View.ALPHA, 0f, 1f).setDuration(900).start()
    }

    override fun onResume() {
        super.onResume()
        Etat.abonner(maj)
        principal.post(horloge)
        if (pageCourante > 0) pages[pageCourante - 1].rafraichir()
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

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (pageCourante == 4 && (pages[3] as PageCourses).retour()) return
        if (pageCourante > 0) { Etat.page(0); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    /* ---------------- Les trois boutons de l'accueil ---------------- */

    /** Concentration : lance une séance de 25 minutes, ou l'arrête si une séance est en cours. */
    private fun toucherConcentration() {
        val phrase = if (Concentration.active) Concentration.traiter(this, "arrête la concentration") { Annonce.dire(this, it) }
            else Concentration.traiter(this, "lance le mode concentration 25 minutes") { Annonce.dire(applicationContext, it) }
        phrase?.let { Annonce.dire(this, it) }
        rafraichirPuces()
    }

    /** Messages : lit à voix haute les nouveaux messages WhatsApp (ou explique comment les activer). */
    private fun toucherMessages() {
        if (!MessagesEcoute.autorise(this)) {
            Annonce.dire(this, "Pour que je lise tes messages WhatsApp, active Mbaku dans la liste qui s'ouvre, puis reviens.")
            try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) {}
            return
        }
        val nonLus = synchronized(MessagesEcoute.recus) { MessagesEcoute.recus.filter { !it.lu }.also { l -> l.forEach { it.lu = true } } }
        val texte = if (nonLus.isEmpty()) "Tu n'as aucun nouveau message. Pour répondre ou écrire à quelqu'un, dis « Mbaku, envoie un message à » puis le nom."
        else {
            val debut = if (nonLus.size == 1) "Tu as un nouveau message. " else "Tu as ${nonLus.size} nouveaux messages. "
            debut + nonLus.takeLast(5).joinToString(" ") { m ->
                (if (m.de == m.conv) "${m.de} dit : " else "${m.de}, dans ${m.conv}, dit : ") + m.texte.take(220) + "."
            } + " Pour répondre, dis « Mbaku, réponds à » puis le nom."
        }
        Annonce.dire(this, texte)
        rafraichirPuces()
    }

    /** Internet : Mbaku t'écoute tout de suite ; dis ce que tu veux chercher. */
    private fun toucherInternet() {
        Etat.phase(Etat.phase, "Dis ce que tu veux chercher sur Internet")
        parler()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        construireReglages()
        demarrerEcoute()
        if (requestCode == 2) (pages[1] as PageSentinelle).activer()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PageSentinelle.REQ_ROLE) (pages[1] as PageSentinelle).activer()
    }

    private fun permissionsDeBase(): List<String> {
        val l = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE, Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
        return l
    }

    private fun demarrerEcoute() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Etat.phase(Phase.ERREUR, "J'ai besoin du micro pour t'entendre")
            return
        }
        if (!EcouteService.ecouteContinue(this)) {
            if (!EcouteService.actif) Etat.phase(Phase.REPOS, "Écoute permanente coupée")
            if (intent?.action == "android.intent.action.VOICE_COMMAND") principal.postDelayed({ parler() }, 300)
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
        if (::onglets.isInitialized && Etat.page != pageCourante) montrer(Etat.page)
        val p = Etat.phase
        if (::bandeau.isInitialized) bandeau.text = "◉  " + p.libelle
        phase.text = p.libelle
        phase.setTextColor(if (p == Phase.ERREUR) Color.rgb(255, 140, 140) else OR_CLAIR)
        detail.text = Etat.detail
        detail.visibility = if (Etat.detail.isEmpty()) View.GONE else View.VISIBLE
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
                else Annonce.dire(this, erreur ?: "Je n'arrive pas à préparer la connexion.")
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
