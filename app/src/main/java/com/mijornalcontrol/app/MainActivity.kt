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
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var auth: FirebaseAuth
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingBackup: String? = null
    private val googleRequestCode = 9001
    private val webClientId = "92993852030-8kpo0inqjei3cahj95dphgifojt9114a.apps.googleusercontent.com"

    inner class AndroidBridge {
        @JavascriptInterface
        fun getAppVersion(): String {
            return try { packageManager.getPackageInfo(packageName, 0).versionName ?: "1.16" } catch (_: Exception) { "1.16" }
        }

        @JavascriptInterface
        fun startGoogleSignIn() {
            runOnUiThread {
                try {
                    val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                        .requestIdToken(webClientId)
                        .requestEmail()
                        .build()
                    val client = GoogleSignIn.getClient(this@MainActivity, options)
                    startActivityForResult(client.signInIntent, googleRequestCode)
                } catch (_: Exception) {
                    sendGoogleResult(false, "No se pudo abrir el acceso de Google.")
                }
            }
        }

        @JavascriptInterface
        fun signOutGoogle() {
            runOnUiThread {
                try {
                    val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                        .requestIdToken(webClientId)
                        .requestEmail()
                        .build()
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
                    } else {
                        android.widget.Toast.makeText(this@MainActivity, "Enlace de actualización no válido", android.widget.Toast.LENGTH_LONG).show()
                    }
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this@MainActivity, "No se pudo abrir la descarga", android.widget.Toast.LENGTH_LONG).show()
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
            override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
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

    private fun sendGoogleResult(success: Boolean, message: String, name: String = "", email: String = "") {
        val safeMessage = org.json.JSONObject.quote(message)
        val safeName = org.json.JSONObject.quote(name)
        val safeEmail = org.json.JSONObject.quote(email)
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.onGoogleAuthResult && window.onGoogleAuthResult($success,$safeMessage,$safeName,$safeEmail);", null)
            }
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
                    } else {
                        sendGoogleResult(false, task.exception?.localizedMessage ?: "Firebase no pudo validar la cuenta.")
                    }
                }
            } catch (e: ApiException) {
                sendGoogleResult(false, "Error de Google Sign-In: " + (e.statusCode.toString()))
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

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
