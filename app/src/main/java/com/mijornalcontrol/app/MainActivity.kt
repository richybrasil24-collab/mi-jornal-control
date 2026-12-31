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
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var auth: FirebaseAuth
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingBackup: String? = null
    private var pendingPdf: String? = null
    private val googleRequestCode = 9001
    private val webClientId = "92993852030-8kpo0inqjei3cahj95dphgifojt9114a.apps.googleusercontent.com"

    inner class AndroidBridge {
        @JavascriptInterface
        fun hasSecurityPin(): String = if (securityPinExists()) "true" else "false"

        @JavascriptInterface
        fun configureSecurityPin(newPin: String, currentPin: String): String {
            if (!newPin.matches(Regex("\\d{6}"))) return "INVALID"
            if (securityPinExists()) {
                val verified = verifyPinInternal(currentPin)
                if (verified != "OK") return verified
            }
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreatePinKey())
                val encrypted = cipher.doFinal(newPin.toByteArray(Charsets.UTF_8))
                pinPreferences().edit()
                    .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                    .putString("ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .putInt("attempts", 0).putLong("locked_until", 0L).apply()
                "OK"
            } catch (_: Exception) { "ERROR" }
        }

        @JavascriptInterface
        fun verifySecurityPin(pin: String): String = verifyPinInternal(pin)

        @JavascriptInterface
        fun getAppVersion(): String {
            return try { packageManager.getPackageInfo(packageName, 0).versionName ?: "1.26" } catch (_: Exception) { "1.26" }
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
                    if (uri.scheme == "https" && (uri.host == "github.com" || uri.host == "objects.githubusercontent.com" || uri.host == "richybrasil24-collab.github.io")) {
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

        @JavascriptInterface
        fun savePdf(filename: String, content: String) {
            runOnUiThread {
                pendingPdf = content
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_TITLE, filename)
                }
                startActivityForResult(intent, 1003)
            }
        }
    }

    private fun pinPreferences() = getSharedPreferences("mjc_security_pin", MODE_PRIVATE)

    private fun securityPinExists(): Boolean =
        !pinPreferences().getString("ciphertext", null).isNullOrBlank() &&
        !pinPreferences().getString("iv", null).isNullOrBlank()

    private fun getOrCreatePinKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "MiJornalControl.SecurityPin.AES"
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    @Synchronized
    private fun verifyPinInternal(pin: String): String {
        if (!pin.matches(Regex("\\d{6}"))) return "INVALID"
        val prefs = pinPreferences()
        val now = System.currentTimeMillis()
        val lockedUntil = prefs.getLong("locked_until", 0L)
        if (now < lockedUntil) return "LOCKED"
        val encryptedText = prefs.getString("ciphertext", null) ?: return "NO_PIN"
        val ivText = prefs.getString("iv", null) ?: return "NO_PIN"
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreatePinKey(),
                javax.crypto.spec.GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP))
            )
            val storedPin = cipher.doFinal(Base64.decode(encryptedText, Base64.NO_WRAP))
            val matches = MessageDigest.isEqual(storedPin, pin.toByteArray(Charsets.UTF_8))
            if (matches) {
                prefs.edit().putInt("attempts", 0).putLong("locked_until", 0L).apply()
                "OK"
            } else {
                val attempts = prefs.getInt("attempts", 0) + 1
                val editor = prefs.edit().putInt("attempts", attempts)
                if (attempts >= 5) editor.putInt("attempts", 0).putLong("locked_until", now + 5 * 60 * 1000L)
                editor.apply()
                if (attempts >= 5) "LOCKED" else "WRONG_PIN"
            }
        } catch (_: Exception) { "ERROR" }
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
        } else if (requestCode == 1003) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            val content = pendingPdf
            pendingPdf = null
            if (uri != null && content != null) {
                try {
                    writeDetailedPdf(uri, content)
                    android.widget.Toast.makeText(this, "Resumen PDF guardado correctamente", android.widget.Toast.LENGTH_LONG).show()
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this, "No se pudo generar el PDF", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }


    private fun writeDetailedPdf(uri: Uri, json: String) {
        val data = org.json.JSONObject(json)
        val rows = data.optJSONArray("rows") ?: org.json.JSONArray()
        val document = android.graphics.pdf.PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val margin = 42f
        val titlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(16, 43, 80); textSize = 20f; typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD) }
        val headingPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(31, 54, 75); textSize = 12f; typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD) }
        val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(42, 56, 72); textSize = 10f }
        val mutedPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(100, 116, 139); textSize = 9f }
        val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(220, 229, 238); strokeWidth = 1f }
        var page: android.graphics.pdf.PdfDocument.Page? = null
        var canvas: android.graphics.Canvas? = null
        var y = 0f
        fun newPage(pageNumber: Int) {
            page?.let { document.finishPage(it) }
            val info = android.graphics.pdf.PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
            page = document.startPage(info)
            canvas = page!!.canvas
            y = 48f
            if (pageNumber == 1) {
                canvas!!.drawText("Mi Jornal Control", margin, y, titlePaint); y += 25f
                canvas!!.drawText("Resumen total detallado", margin, y, headingPaint); y += 18f
                canvas!!.drawText("Generado: " + data.optString("generatedAt"), margin, y, mutedPaint); y += 16f
                val profile = data.optString("profile")
                if (profile.isNotBlank()) { canvas!!.drawText("Trabajador: " + profile.take(75), margin, y, textPaint); y += 16f }
                canvas!!.drawText("Días trabajados: " + data.optInt("workedDays") + "    Días no trabajados: " + data.optInt("notWorkedDays"), margin, y, textPaint); y += 15f
                canvas!!.drawText("Horas: " + String.format(java.util.Locale.getDefault(), "%.2f", data.optDouble("hours")) + "    Ganancia: " + data.optDouble("earned") + " " + data.optString("currency"), margin, y, textPaint); y += 15f
                canvas!!.drawText("Total recibido: " + data.optDouble("received") + " " + data.optString("currency"), margin, y, textPaint); y += 18f
                canvas!!.drawLine(margin, y, pageWidth - margin, y, linePaint); y += 16f
            } else {
                canvas!!.drawText("Mi Jornal Control - Resumen detallado (continuación)", margin, y, headingPaint); y += 22f
            }
        }
        var pageNumber = 1
        newPage(pageNumber)
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            if (y > pageHeight - 78f) { pageNumber++; newPage(pageNumber) }
            val status = item.optString("status")
            val date = item.optString("date")
            val weekday = item.optString("weekday")
            val capitalDay = if (weekday.isNotEmpty()) weekday.substring(0, 1).uppercase() + weekday.substring(1) else weekday
            canvas!!.drawText("$date  $capitalDay  -  $status", margin, y, headingPaint); y += 14f
            if (status == "Trabajado") {
                val type = item.optString("type", "Jornada")
                val start = item.optString("start", "—")
                val end = item.optString("end", "—")
                val hours = String.format(java.util.Locale.getDefault(), "%.2f", item.optDouble("hours"))
                val amount = item.optDouble("amount")
                val breakMinutes = item.optInt("breakMin")
                canvas!!.drawText("$type | $start - $end | Descanso: $breakMinutes min | $hours h | $amount " + data.optString("currency"), margin + 8f, y, textPaint); y += 13f
                val note = item.optString("note")
                if (note.isNotBlank()) { canvas!!.drawText("Nota: " + note.take(90), margin + 8f, y, mutedPaint); y += 12f }
            } else {
                canvas!!.drawText("Sin jornada registrada en este día laborable.", margin + 8f, y, mutedPaint); y += 13f
            }
            canvas!!.drawLine(margin, y, pageWidth - margin, y, linePaint); y += 10f
        }
        page?.let { document.finishPage(it) }
        contentResolver.openOutputStream(uri)?.use { output -> document.writeTo(output) }
        document.close()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
