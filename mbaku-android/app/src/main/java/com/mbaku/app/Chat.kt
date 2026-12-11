package com.mbaku.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Historique des échanges avec Mbaku (gardé sur le téléphone), avec les liens qu'il donne. */
object Journal {
    class Echange(val q: String, val r: String, val liens: List<String>, val t: Long)

    private val principal = Handler(Looper.getMainLooper())
    private val abonnes = mutableSetOf<() -> Unit>()
    private var cache: MutableList<Echange>? = null

    fun abonner(f: () -> Unit) { abonnes += f }
    fun desabonner(f: () -> Unit) { abonnes -= f }

    @Synchronized
    fun tous(c: Context): List<Echange> {
        cache?.let { return it.toList() }
        val l = mutableListOf<Echange>()
        try {
            val a = JSONArray(c.getSharedPreferences("mbaku", Context.MODE_PRIVATE).getString("journal_chat", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val li = o.optJSONArray("l") ?: JSONArray()
                l += Echange(o.optString("q"), o.optString("r"), List(li.length()) { li.optString(it) }, o.optLong("t"))
            }
        } catch (_: Exception) {}
        cache = l
        return l.toList()
    }

    @Synchronized
    fun ajouter(c: Context, q: String, r: String, liens: List<String> = emptyList()) {
        val l = (cache ?: tous(c).toMutableList().also { cache = it })
        l += Echange(q.trim(), r.trim(), liens, System.currentTimeMillis())
        while (l.size > 80) l.removeAt(0)
        val a = JSONArray()
        for (e in l) a.put(JSONObject().put("q", e.q).put("r", e.r).put("l", JSONArray(e.liens)).put("t", e.t))
        c.getSharedPreferences("mbaku", Context.MODE_PRIVATE).edit().putString("journal_chat", a.toString()).apply()
        principal.post { abonnes.toList().forEach { it() } }
    }

    @Synchronized
    fun effacer(c: Context) {
        cache = mutableListOf()
        c.getSharedPreferences("mbaku", Context.MODE_PRIVATE).edit().remove("journal_chat").apply()
        principal.post { abonnes.toList().forEach { it() } }
    }
}

/**
 * Onglet Chat : tout ce que tu as dit à Mbaku et ce qu'il t'a répondu, avec les liens à toucher.
 * Tu peux aussi lui écrire ici quand tu ne peux pas parler.
 */
class PageChat(a: Activity, ui: Ui) : Page(a, ui) {
    private val fil = ui.colonne()
    private val champ: EditText
    private var enCours = false
    private val maj: () -> Unit = { afficher() }

    init {
        enTete("CHAT", "Tes échanges avec Mbaku")
        contenu.addView(astuce("Ce que Mbaku te dit à voix haute s'écrit ici, avec les liens qu'il te donne. Touche un lien pour l'ouvrir."))
        contenu.addView(fil.apply { setPadding(0, ui.px(10), 0, ui.px(10)) })

        val saisie = ui.ligne().apply { setPadding(0, ui.px(8), 0, 0) }
        champ = EditText(a).apply {
            hint = "Écris à Mbaku…"
            setHintTextColor(Ui.GRIS); setTextColor(Ui.BLANC); textSize = 15f
            background = ui.verre(20f, 0x1CFFFFFF, 0x44F2C46D)
            setPadding(ui.px(14), ui.px(12), ui.px(14), ui.px(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { envoyer(); true } else false }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = ui.px(8) }
        }
        saisie.addView(champ)
        saisie.addView(ui.bouton("Envoyer") { envoyer() }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
        contenu.addView(saisie)
        contenu.addView(ui.texte("Effacer le chat", 12f, Ui.GRIS).apply {
            gravity = Gravity.END; setPadding(0, ui.px(14), ui.px(4), 0)
            setOnClickListener { Journal.effacer(a) }
        })
        Journal.abonner(maj)
    }

    override fun rafraichir() = afficher()

    private fun afficher() {
        fil.removeAllViews()
        val l = Journal.tous(a)
        if (l.isEmpty()) {
            fil.addView(ui.texte("Pas encore d'échange. Parle à Mbaku ou écris-lui en bas.", 15f, Ui.GRIS).apply { setPadding(0, ui.px(16), 0, ui.px(16)) })
        }
        val f = SimpleDateFormat("d MMM · HH:mm", Locale.FRANCE)
        for (e in l.takeLast(40)) {
            fil.addView(ui.texte(f.format(Date(e.t)), 11f, Ui.GRIS, centre = true).apply { setPadding(0, ui.px(14), 0, ui.px(6)) })
            if (e.q.isNotBlank()) fil.addView(bulle(e.q, moi = true))
            fil.addView(bulle(e.r, moi = false, liens = e.liens))
        }
        if (enCours) fil.addView(bulle("…", moi = false))
        (vue as ScrollView).post { (vue as ScrollView).fullScroll(View.FOCUS_DOWN) }
    }

    /** Une bulle de message : interligne aéré et marges, pour que rien ne se chevauche. */
    private fun bulle(t: String, moi: Boolean, liens: List<String> = emptyList()): View {
        val b = ui.colonne().apply {
            background = if (moi) ui.verre(18f, 0x33F2C46D, 0x55F2C46D) else ui.verre(18f, 0x1CFFFFFF, 0x26FFFFFF)
            setPadding(ui.px(14), ui.px(10), ui.px(14), ui.px(10))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                gravity = if (moi) Gravity.END else Gravity.START
                topMargin = ui.px(4); bottomMargin = ui.px(6)
                if (moi) leftMargin = ui.px(48) else rightMargin = ui.px(48)
            }
        }
        b.addView(ui.texte(t, 15f, if (moi) Ui.OR_CLAIR else Ui.BLANC).apply {
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(-2, -2)
            setTextIsSelectable(true)
        })
        for (lien in liens) {
            val nom = try { Uri.parse(lien).host?.removePrefix("www.") ?: lien } catch (_: Exception) { lien }
            b.addView(ui.texte("🔗  $nom", 14f, Ui.OR, gras = true).apply {
                gravity = Gravity.START
                layoutParams = LinearLayout.LayoutParams(-2, -2)
                setPadding(0, ui.px(8), 0, ui.px(2))
                setOnClickListener { try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(lien))) } catch (_: Exception) {} }
            })
        }
        return b
    }

    private fun envoyer() {
        val q = champ.text.toString().trim()
        if (q.isEmpty() || enCours) return
        champ.setText("")
        (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(champ.windowToken, 0)
        enCours = true
        fil.addView(bulle(q, moi = true))
        fil.addView(bulle("…", moi = false))
        (vue as ScrollView).post { (vue as ScrollView).fullScroll(View.FOCUS_DOWN) }
        Thread {
            val r = Cerveau.demander(a, q)
            val (texte, action) = Actions.extraire(r.texte)
            a.runOnUiThread {
                enCours = false
                val souci = action?.let { try { Actions.executer(a, it) {} } catch (_: Exception) { "Je n'ai pas pu le faire." } }
                Journal.ajouter(a, q, listOfNotNull(texte.ifBlank { null }, souci).joinToString(" ").ifBlank { "C'est fait." }, r.liens)
            }
        }.start()
    }
}
