package com.dembux.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Mise à jour automatique : à l'ouverture, Dembux regarde sur GitHub si une version plus récente existe.
 * Si oui, il propose de l'installer : il la télécharge et lance l'installation lui-même
 * (Android demande juste de confirmer).
 */
object MiseAJour {
    const val ACTION_STATUT = "com.dembux.app.MAJ_STATUT"
    private const val API = "https://api.github.com/repos/demdembk-crypto/Ia-dodo/releases/latest"

    private var derniereVerif = 0L
    private var refusee = 0
    private var enCours = false
    /** Lien de l'APK à installer quand l'utilisateur revient des réglages « sources inconnues ». */
    private var enAttente: String? = null

    /** À appeler dans onResume : vérifie au plus une fois par heure. */
    fun verifier(a: Activity) {
        enAttente?.let { url ->
            if (Build.VERSION.SDK_INT < 26 || a.packageManager.canRequestPackageInstalls()) { enAttente = null; installer(a, url) }
            return
        }
        if (enCours || System.currentTimeMillis() - derniereVerif < 60 * 60_000) return
        derniereVerif = System.currentTimeMillis()
        Thread {
            try {
                val c = URL(API).openConnection() as HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                val j = try { JSONObject(c.inputStream.bufferedReader().use { it.readText() }) } finally { c.disconnect() }
                val num = Regex("(\\d+)$").find(j.optString("tag_name"))?.value?.toIntOrNull() ?: return@Thread
                val apk = j.optJSONArray("assets")?.let { arr ->
                    (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") }
                }?.optString("browser_download_url").orEmpty()
                if (num <= BuildConfig.NUMERO || num == refusee || apk.isEmpty()) return@Thread
                a.runOnUiThread {
                    if (a.isFinishing) return@runOnUiThread
                    AlertDialog.Builder(a)
                        .setTitle("Nouvelle version de Dembux")
                        .setMessage("La version $num est disponible. Je l'installe maintenant ? Tu gardes ton code et tes réglages.")
                        .setPositiveButton("Installer") { _, _ -> installer(a, apk) }
                        .setNegativeButton("Plus tard") { _, _ -> refusee = num }
                        .show()
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun installer(a: Activity, url: String) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            enAttente = url
            Toast.makeText(a, "Autorise Dembux à installer des applis, puis reviens.", Toast.LENGTH_LONG).show()
            try {
                a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
            } catch (_: Exception) { enAttente = null }
            return
        }
        if (enCours) return
        enCours = true
        Toast.makeText(a, "Téléchargement de la mise à jour…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val pi = a.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    .apply { setAppPackageName(a.packageName) }
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 15_000; c.readTimeout = 60_000
                    c.instanceFollowRedirects = true
                    try {
                        c.inputStream.use { entree ->
                            s.openWrite("Dembux.apk", 0, -1).use { sortie -> entree.copyTo(sortie); s.fsync(sortie) }
                        }
                    } finally { c.disconnect() }
                    val retour = Intent(a, MainActivity::class.java).setAction(ACTION_STATUT)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    s.commit(PendingIntent.getActivity(a, 42, retour, flags).intentSender)
                }
            } catch (e: Exception) {
                a.runOnUiThread { Toast.makeText(a, "Mise à jour impossible : ${e.message}", Toast.LENGTH_LONG).show() }
            } finally {
                enCours = false
            }
        }.start()
    }

    /** Réponse d'Android à l'installation (à appeler depuis onNewIntent). */
    fun statut(a: Activity, intent: Intent): Boolean {
        if (intent.action != ACTION_STATUT) return false
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmer = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirmer != null) a.startActivity(confirmer.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            PackageInstaller.STATUS_FAILURE_ABORTED -> Toast.makeText(a, "Mise à jour annulée.", Toast.LENGTH_SHORT).show()
            else -> Toast.makeText(a, "La mise à jour a échoué : " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "erreur inconnue"), Toast.LENGTH_LONG).show()
        }
        return true
    }
}
