package com.dembux.app

import android.app.admin.DevicePolicyManager
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.net.HttpURLConnection
import java.net.URL

/**
 * Contrôle de la sentinelle, toutes les 15 minutes (même téléphone verrouillé, même après redémarrage) :
 * santé de Zaraki, applis installées hors Play Store, services d'accessibilité et administrateurs suspects,
 * débogage USB laissé ouvert.
 */
class SentinelleJob : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        if (!Sentinelle.active(this)) return false
        Thread {
            try { controler(applicationContext) } catch (_: Exception) {}
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?) = true

    companion object {
        /** Magasins d'applis de confiance. */
        private val MAGASINS = setOf(
            "com.android.vending", "com.sec.android.app.samsungapps", "com.huawei.appmarket",
            "com.xiaomi.market", "com.xiaomi.mipicks", "com.heytap.market", "com.oppo.market",
            "com.google.android.feedback"
        )
        /** Éditeurs de confiance pour l'accessibilité et l'administration de l'appareil. */
        private val CONFIANCE = listOf("com.google.", "com.android.", "com.samsung.", "com.sec.", "com.dembux.")

        fun controler(c: Context) {
            val p = Sentinelle.prefs(c)
            if (!p.getBoolean("sentinelle", false)) return
            zaraki(c)
            Notifs.relever(c)
            applis(c)
            accessibilite(c)
            admins(c)
            debogage(c)
            p.edit().putLong("sentinelleDernier", System.currentTimeMillis()).apply()
        }

        private fun repond(url: String): Boolean = try {
            val co = URL(url).openConnection() as HttpURLConnection
            co.connectTimeout = 15_000; co.readTimeout = 20_000
            try { co.responseCode in 200..499 } finally { co.disconnect() }
        } catch (_: Exception) { false }

        /** Zaraki et la page des courses répondent-ils ? Railway les relance tout seul s'ils plantent. */
        private fun zaraki(c: Context) {
            val p = Sentinelle.prefs(c)
            for ((nom, url) in listOf("Zaraki" to BuildConfig.ZARAKI_URL + "/etat", "La page des courses" to BuildConfig.SERVEUR + "/")) {
                val cle = "panne_$nom"
                val ok = repond(url) || repond(url) // deuxième essai avant d'alerter
                val echecs = if (ok) 0 else p.getInt(cle, 0) + 1
                val avant = p.getInt(cle, 0)
                p.edit().putInt(cle, echecs).apply()
                if (echecs == 2) Sentinelle.alerter(c, "$nom ne répond plus",
                    "Le serveur ne répond pas depuis 30 minutes. Il redémarre automatiquement ; je te bipe dès qu'il revient.", true)
                if (ok && avant >= 2) Sentinelle.alerter(c, "$nom est revenu", "Le serveur répond de nouveau normalement.", false)
            }
            p.edit().putBoolean("zarakiOk", p.getInt("panne_Zaraki", 0) < 2).apply()
        }

        private fun installateur(pm: PackageManager, pkg: String): String? = try {
            if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(pkg).installingPackageName
            else @Suppress("DEPRECATION") pm.getInstallerPackageName(pkg)
        } catch (_: Exception) { null }

        /** Nouvelle appli installée hors d'un magasin officiel : alerte forte + bouton « Désinstaller ». */
        private fun applis(c: Context) {
            val p = Sentinelle.prefs(c)
            val pm = c.packageManager
            @Suppress("DEPRECATION")
            val tout = pm.getInstalledApplications(0)
                .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != c.packageName }
            val actuelles = tout.map { it.packageName }.toSet()
            val connues = p.getStringSet("applisConnues", null)
            p.edit().putStringSet("applisConnues", actuelles).apply()
            if (connues == null) return // premier passage : on mémorise sans alerter
            for (app in tout.filter { it.packageName !in connues }) {
                val nom = pm.getApplicationLabel(app).toString()
                val source = installateur(pm, app.packageName)
                if (source in MAGASINS) {
                    Sentinelle.alerter(c, "Nouvelle appli : $nom", "Installée depuis un magasin officiel. Rien d'anormal.", false)
                } else {
                    Sentinelle.alerter(c, "Appli inconnue installée : $nom",
                        "Elle ne vient pas du Play Store. Si ce n'est pas toi qui l'as installée, désinstalle-la tout de suite.", true,
                        "Désinstaller" to Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.packageName)))
                }
            }
        }

        private fun nomAppli(c: Context, pkg: String): String = try {
            c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { pkg }

        private fun estSysteme(c: Context, pkg: String) = try {
            c.packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
        } catch (_: Exception) { false }

        private fun suspect(c: Context, pkg: String) =
            !estSysteme(c, pkg) && CONFIANCE.none { pkg.startsWith(it) }

        /** Les virus bancaires passent par l'accessibilité pour lire l'écran et cliquer à ta place. */
        private fun accessibilite(c: Context) {
            val p = Sentinelle.prefs(c)
            val liste = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val pkgs = liste.split(':').mapNotNull { it.substringBefore('/').takeIf { s -> s.isNotBlank() } }.toSet()
            val vus = p.getStringSet("accessVus", emptySet()) ?: emptySet()
            for (pkg in pkgs.filter { it !in vus && suspect(c, it) }) {
                Sentinelle.alerter(c, "Accès à ton écran : ${nomAppli(c, pkg)}",
                    "Cette appli peut lire ton écran et cliquer à ta place. Si tu ne la connais pas, coupe-la dans Accessibilité puis désinstalle-la.", true,
                    "Ouvrir Accessibilité" to Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            p.edit().putStringSet("accessVus", pkgs).apply()
        }

        /** Une appli « administrateur » peut bloquer sa propre désinstallation. */
        private fun admins(c: Context) {
            val p = Sentinelle.prefs(c)
            val dpm = c.getSystemService(DevicePolicyManager::class.java) ?: return
            val pkgs = dpm.activeAdmins.orEmpty().map { it.packageName }.toSet()
            val vus = p.getStringSet("adminsVus", emptySet()) ?: emptySet()
            for (pkg in pkgs.filter { it !in vus && suspect(c, it) }) {
                Sentinelle.alerter(c, "Appli administrateur : ${nomAppli(c, pkg)}",
                    "Elle a des droits spéciaux sur ton téléphone. Si tu ne la connais pas, retire-lui ses droits puis désinstalle-la.", true,
                    "Voir les détails" to Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
            }
            p.edit().putStringSet("adminsVus", pkgs).apply()
        }

        /** Débogage USB ouvert : quelqu'un qui branche ton téléphone peut y installer des choses. */
        private fun debogage(c: Context) {
            val p = Sentinelle.prefs(c)
            val on = Settings.Global.getInt(c.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
            if (on && !p.getBoolean("adbSignale", false)) {
                Sentinelle.alerter(c, "Débogage USB activé",
                    "Si tu ne t'en sers pas, coupe-le dans les Options pour les développeurs.", false,
                    "Ouvrir les réglages" to Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            }
            p.edit().putBoolean("adbSignale", on).apply()
        }
    }
}
