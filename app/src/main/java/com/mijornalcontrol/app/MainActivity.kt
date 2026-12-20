package com.mijornalcontrol.app

import android.app.Activity
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.ValueCallback
import android.webkit.JavascriptInterface
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var auth: FirebaseAuth
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingBackup: String? = null
    private val googleRequestCode = 9001
    private val webClientId = "92993852030-8kpo0inqjei3cahj95dphgifojt9114a.apps.googleusercontent.com"
    private val downloadExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var cancelUpdateDownload = false
    @Volatile private var updateConnection: HttpURLConnection? = null
    private var downloadedApk: File? = null
    private var awaitingInstallPermission = false
    private fun updateApkFile(): File = File(File(filesDir, "updates"), "Mi-Jornal-Control-update.apk")
    private val mainHandler = Handler(Looper.getMainLooper())

    inner class AndroidBridge {
        @JavascriptInterface
        fun getAppVersion(): String {
            return try { packageManager.getPackageInfo(packageName, 0).versionName ?: "1.26" } catch (_: Exception) { "1.26" }
        }

        @JavascriptInterface
        fun downloadUpdate(url: String) {
            runOnUiThread { beginUpdateDownload(url) }
        }

        @JavascriptInterface
        fun cancelUpdate() {
            cancelUpdateDownload = true
            updateConnection?.disconnect()
        }

        @JavascriptInterface
        fun installDownloadedUpdate() {
            runOnUiThread { installDownloadedApk() }
        }

        @JavascriptInterface
        fun startGoogleSignIn() {
            runOnUiThread {
                try {
                    val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                        .requestIdToken(webClientId).requestEmail().build()
                    val client = GoogleSignIn.getClient(this@MainActivity, options)
                    startActivityForResult(client.signInIntent, googleRequestCode)
                } catch (_: Exception) { sendGoogleResult(false, "No se pudo abrir el acceso de Google.") }
            }
        }

        @JavascriptInterface
        fun signOutGoogle() {
            runOnUiThread {
                try {
                    val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                        .requestIdToken(webClientId).requestEmail().build()
                    val client = GoogleSignIn.getClient(this@MainActivity, options)
                    auth.signOut()
                    client.signOut().addOnCompleteListener { task ->
                        val success = task.isSuccessful
                        val message = if (success) "Sesión cerrada correctamente." else "No se pudo cerrar completamente la sesión de Google."
                        val safeMessage = org.json.JSONObject.quote(message)
                        runOnUiThread {
                            if (::webView.isInitialized) webView.evaluateJavascript("window.onGoogleSignOutResult && window.onGoogleSignOutResult($success,$safeMessage);", null)
                        }
                    }
                } catch (e: Exception) {
                    val safeMessage = org.json.JSONObject.quote(e.localizedMessage ?: "No se pudo cerrar la sesión.")
                    if (::webView.isInitialized) webView.evaluateJavascript("window.onGoogleSignOutResult && window.onGoogleSignOutResult(false,$safeMessage);", null)
                }
            }
        }

        @JavascriptInterface
        fun openExternal(url: String) {
            runOnUiThread {
                try {
                    val uri = Uri.parse(url)
                    if (uri.scheme == "https" && (uri.host == "github.com" || uri.host == "objects.githubusercontent.com")) {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } else android.widget.Toast.makeText(this@MainActivity, "Enlace no válido", android.widget.Toast.LENGTH_LONG).show()
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this@MainActivity, "No se pudo abrir el enlace", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }

        @JavascriptInterface
        fun saveBackup(filename: String, content: String) {
            runOnUiThread {
                pendingBackup = content
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, filename)
                }
                startActivityForResult(intent, 1002)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        auth = FirebaseAuth.getInstance()
        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = true
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: WebChromeClient.FileChooserParams?): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val intent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    type = "application/json"
                    addCategory(Intent.CATEGORY_OPENABLE)
                }
                return try { startActivityForResult(intent, 1001); true }
                catch (_: Exception) { fileCallback = null; false }
            }
        }
        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")
    }

    override fun onResume() {
        super.onResume()
        if (awaitingInstallPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.canRequestPackageInstalls()) {
            awaitingInstallPermission = false
            mainHandler.post { installDownloadedApk() }
        }
    }

    private fun beginUpdateDownload(downloadUrl: String) {
        val uri = try { Uri.parse(downloadUrl) } catch (_: Exception) { null }
        if (uri == null || uri.scheme != "https" || uri.host != "github.com" ||
            !uri.path.orEmpty().startsWith("/richybrasil24-collab/mi-jornal-control/releases/download/")) {
            sendUpdateError("El enlace de actualización no es válido.")
            return
        }
        cancelUpdateDownload = false
        downloadedApk?.delete()
        downloadedApk = null
        downloadExecutor.execute {
            var connection: HttpURLConnection? = null
            try {
                val target = URL(downloadUrl)
                connection = (target.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 20000
                    readTimeout = 30000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "MiJornalControl-Android")
                }
                updateConnection = connection
                connection.connect()
                val finalHost = URL(connection.url.toString()).host
                if (finalHost != "release-assets.githubusercontent.com" &&
                    finalHost != "objects.githubusercontent.com" && finalHost != "github.com") {
                    throw IllegalStateException("El servidor de descarga no es válido.")
                }
                if (connection.responseCode !in 200..299) throw IllegalStateException("El servidor no pudo entregar la actualización.")
                val total = connection.contentLengthLong
                val output = updateApkFile().apply { parentFile?.mkdirs() }
                connection.inputStream.use { input ->
                    FileOutputStream(output).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var downloaded = 0L
                        var lastPercent = -1
                        while (true) {
                            if (cancelUpdateDownload) throw InterruptedException("Descarga cancelada.")
                            val count = input.read(buffer)
                            if (count < 0) break
                            out.write(buffer, 0, count)
                            downloaded += count
                            if (total > 0) {
                                val percent = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    sendUpdateProgress(percent, downloaded, total)
                                }
                            } else if (downloaded % (512 * 1024) < buffer.size) {
                                sendUpdateProgress(-1, downloaded, -1)
                            }
                        }
                        out.fd.sync()
                    }
                }
                if (cancelUpdateDownload) throw InterruptedException("Descarga cancelada.")
                if (!output.isFile || output.length() < 100_000L) throw IllegalStateException("El archivo descargado está incompleto.")
                downloadedApk = output
                mainHandler.post {
                    if (::webView.isInitialized) webView.evaluateJavascript("window.onUpdateDownloadComplete && window.onUpdateDownloadComplete();", null)
                }
            } catch (e: InterruptedException) {
                mainHandler.post { if (::webView.isInitialized) webView.evaluateJavascript("window.onUpdateDownloadCancelled && window.onUpdateDownloadCancelled();", null) }
            } catch (e: Exception) {
                val message = org.json.JSONObject.quote(e.localizedMessage ?: "No se pudo descargar la actualización.")
                mainHandler.post { if (::webView.isInitialized) webView.evaluateJavascript("window.onUpdateDownloadError && window.onUpdateDownloadError($message);", null) }
            } finally {
                connection?.disconnect()
                if (updateConnection === connection) updateConnection = null
            }
        }
    }

    private fun sendUpdateProgress(percent: Int, downloaded: Long, total: Long) {
        mainHandler.post {
            if (::webView.isInitialized) webView.evaluateJavascript(
                "window.onUpdateDownloadProgress && window.onUpdateDownloadProgress($percent,$downloaded,$total);", null
            )
        }
    }

    private fun sendUpdateError(message: String) {
        val safe = org.json.JSONObject.quote(message)
        if (::webView.isInitialized) webView.evaluateJavascript("window.onUpdateDownloadError && window.onUpdateDownloadError($safe);", null)
    }

    private fun installDownloadedApk() {
        // Recupera el APK guardado aunque Android haya recreado la Activity.
        val apk = downloadedApk?.takeIf { it.isFile && it.length() > 100_000L }
            ?: updateApkFile().takeIf { it.isFile && it.length() > 100_000L }
        if (apk == null) {
            sendUpdateError("No se encontró el APK descargado. Vuelve a descargar la actualización.")
            return
        }
        downloadedApk = apk
        try {
            val archiveInfo = packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
            if (archiveInfo?.packageName != packageName) {
                sendUpdateError("El archivo descargado no es una actualización válida de Mi Jornal Control. Vuelve a descargarlo.")
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                val settings = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName"))
                awaitingInstallPermission = true
                startActivity(settings)
                android.widget.Toast.makeText(this, "Permite instalar aplicaciones desde Mi Jornal Control y vuelve para pulsar Instalar.", android.widget.Toast.LENGTH_LONG).show()
                return
            }
            val contentUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
            val install = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                clipData = android.content.ClipData.newUri(contentResolver, "Actualización de Mi Jornal Control", contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(install)
        } catch (e: Exception) {
            sendUpdateError("Android no pudo abrir el instalador: " + (e.localizedMessage ?: "error desconocido") + ". El APK descargado se conserva; puedes volver a intentarlo.")
        }
    }

    private fun sendGoogleResult(success: Boolean, message: String, name: String = "", email: String = "") {
        val safeMessage = org.json.JSONObject.quote(message)
        val safeName = org.json.JSONObject.quote(name)
        val safeEmail = org.json.JSONObject.quote(email)
        runOnUiThread {
            if (::webView.isInitialized) webView.evaluateJavascript("window.onGoogleAuthResult && window.onGoogleAuthResult($success,$safeMessage,$safeName,$safeEmail);", null)
        }
    }

    @Deprecated("Deprecated in Android API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == googleRequestCode) {
            if (resultCode != RESULT_OK || data == null) {
                sendGoogleResult(false, "Inicio de sesión cancelado.")
                return
            }
            try {
                val account = GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)
                val idToken = account.idToken
                if (idToken.isNullOrBlank()) {
                    sendGoogleResult(false, "Google no devolvió el token de acceso. Revisa el cliente OAuth web.")
                    return
                }
                val credential = GoogleAuthProvider.getCredential(idToken, null)
                auth.signInWithCredential(credential).addOnCompleteListener(this) { task ->
                    if (task.isSuccessful) {
                        val user = auth.currentUser
                        sendGoogleResult(true, "Sesión iniciada con Google.", user?.displayName ?: account.displayName ?: "", user?.email ?: account.email ?: "")
                    } else sendGoogleResult(false, task.exception?.localizedMessage ?: "Firebase no pudo validar la cuenta.")
                }
            } catch (e: ApiException) {
                sendGoogleResult(false, "Error de Google Sign-In: " + e.statusCode)
            } catch (e: Exception) {
                sendGoogleResult(false, e.localizedMessage ?: "No se pudo completar el inicio de sesión.")
            }
        } else if (requestCode == 1001) {
            val result = if (resultCode == RESULT_OK) data?.data?.let { arrayOf(it) } else null
            fileCallback?.onReceiveValue(result)
            fileCallback = null
        } else if (requestCode == 1002) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            val content = pendingBackup
            pendingBackup = null
            if (uri != null && content != null) {
                try {
                    contentResolver.openOutputStream(uri)?.use { stream -> stream.write(content.toByteArray(Charsets.UTF_8)) }
                    android.widget.Toast.makeText(this, "Respaldo guardado correctamente", android.widget.Toast.LENGTH_LONG).show()
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this, "No se pudo guardar el respaldo", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onDestroy() {
        cancelUpdateDownload = true
        updateConnection?.disconnect()
        downloadExecutor.shutdownNow()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
