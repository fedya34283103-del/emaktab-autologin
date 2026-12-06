package uz.emaktab.autologin

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var uiWebView: WebView
    private lateinit var workerWebView: WebView
    private val mainHandler = Handler(Looper.getMainLooper())

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val FILE_CHOOSER_CODE = 4091

    private var currentAttemptId = 0L
    private var currentLogin = ""
    private var currentPassword = ""
    private var isAttempting = false
    private var loginSubmitted = false
    private var timeoutRunnable: Runnable? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        workerWebView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    val attemptAtStart = currentAttemptId
                    if (!isAttempting || url == null) return

                    // Muvaffaqiyatli kirilganda (login sahifasidan chiqib asosiy sahifaga o'tsa)
                    if (url.contains("emaktab.uz") && !url.contains("login.emaktab.uz")) {
                        finishAttempt(attemptAtStart, true, "eMaktabga muvaffaqiyatli kirdi")
                        return
                    }

                    // Login sahifasi yuklanganda login va parolni kiritish
                    if (url.contains("login.emaktab.uz") && !loginSubmitted) {
                        loginSubmitted = true
                        val safeLogin = JSONObject.quote(currentLogin)
                        val safePass = JSONObject.quote(currentPassword)

                        val injectJs = """
                            (function() {
                                var passEl = document.querySelector('input[type="password"], input[name*="password" i], input[id*="password" i]');
                                var allInputs = Array.from(document.querySelectorAll('input'));
                                var loginEl = document.querySelector('input[name*="login" i], input[id*="login" i], input[name*="user" i], input[id*="user" i], input[type="email"]');

                                if (!loginEl && passEl) {
                                    var idx = allInputs.indexOf(passEl);
                                    for (var i = idx - 1; i >= 0; i--) {
                                        var t = (allInputs[i].type || '').toLowerCase();
                                        if (t === 'text' || t === 'email' || t === 'tel' || t === '') {
                                            loginEl = allInputs[i];
                                            break;
                                        }
                                    }
                                }
                                if (!loginEl) {
                                    loginEl = allInputs.find(function(inp) {
                                        var t = (inp.type || '').toLowerCase();
                                        return t === 'text' || t === 'email' || t === '';
                                    });
                                }

                                if (!loginEl || !passEl) {
                                    return "NO_FORM";
                                }

                                function setNativeValue(el, val) {
                                    el.focus();
                                    var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
                                    if (setter && setter.set) {
                                        setter.set.call(el, val);
                                    } else {
                                        el.value = val;
                                    }
                                    el.dispatchEvent(new Event('input', { bubbles: true }));
                                    el.dispatchEvent(new Event('change', { bubbles: true }));
                                }

                                setNativeValue(loginEl, $safeLogin);
                                setNativeValue(passEl, $safePass);

                                setTimeout(function() {
                                    var btnEl = document.querySelector('button[type="submit"], input[type="submit"], button.login-btn, .btn-login');
                                    if (!btnEl) {
                                        btnEl = Array.from(document.querySelectorAll('button')).find(function(b) {
                                            var txt = (b.innerText || b.textContent || '').toLowerCase();
                                            return txt.includes('kirish') || txt.includes('войти') || txt.includes('login') || txt.includes('sign in');
                                        });
                                    }
                                    if (btnEl) {
                                        btnEl.click();
                                    } else if (passEl.form) {
                                        passEl.form.submit();
                                    }
                                }, 400);

                                return "SUBMITTED";
                            })();
                        """.trimIndent()

                        mainHandler.postDelayed({
                            if (!isAttempting || currentAttemptId != attemptAtStart) return@postDelayed
                            view?.evaluateJavascript(injectJs) { res ->
                                if (!isAttempting || currentAttemptId != attemptAtStart) return@evaluateJavascript
                                if (res != null && res.contains("NO_FORM")) {
                                    finishAttempt(attemptAtStart, false, "Login formasi topilmadi")
                                }
                            }
                        }, 450)
                    } else if (url.contains("login.emaktab.uz") && loginSubmitted) {
                        // Forma yuborilgandan keyin sahifa o'zgarmasa, xabar matnini tekshirish
                        mainHandler.postDelayed({
                            if (!isAttempting || currentAttemptId != attemptAtStart) return@postDelayed
                            val curUrl = view?.url ?: ""
                            if (curUrl.contains("emaktab.uz") && !curUrl.contains("login.emaktab.uz")) {
                                finishAttempt(attemptAtStart, true, "eMaktabga muvaffaqiyatli kirdi")
                                return@postDelayed
                            }
                            view?.evaluateJavascript(
                                "(function(){ return document.body ? document.body.innerText : ''; })();"
                            ) { text ->
                                if (!isAttempting || currentAttemptId != attemptAtStart) return@evaluateJavascript
                                val lower = (text ?: "").lowercase()
                                when {
                                    lower.contains("noto‘g‘ri") || lower.contains("noto'g'ri") ||
                                    lower.contains("неверн") || lower.contains("xato") || lower.contains("ошибк") ->
                                        finishAttempt(attemptAtStart, false, "Login yoki parol noto'g'ri")
                                    lower.contains("captcha") || lower.contains("капча") ->
                                        finishAttempt(attemptAtStart, false, "Captcha himoyasi chiqdi")
                                    else ->
                                        finishAttempt(attemptAtStart, false, "Kirish tasdiqlanmadi")
                                }
                            }
                        }, 1800)
                    }
                }
            }
        }

        uiWebView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback

                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    return try {
                        startActivityForResult(
                            Intent.createChooser(intent, "Faylni tanlang"),
                            FILE_CHOOSER_CODE
                        )
                        true
                    } catch (e: Exception) {
                        this@MainActivity.filePathCallback = null
                        false
                    }
                }
            }

            addJavascriptInterface(EmaktabBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/index.html")
        }

        setContentView(uiWebView)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == FILE_CHOOSER_CODE) {
            val cb = filePathCallback
            filePathCallback = null
            if (cb != null) {
                val results = if (resultCode == Activity.RESULT_OK && data?.data != null) {
                    arrayOf(data.data!!)
                } else {
                    null
                }
                cb.onReceiveValue(results)
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun finishAttempt(attemptId: Long, success: Boolean, message: String) {
        if (!isAttempting || attemptId != currentAttemptId) return
        isAttempting = false
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        workerWebView.stopLoading()

        val jsCallback =
            "if (window.onNativeLoginResult) { window.onNativeLoginResult($success, ${JSONObject.quote(message)}); }"
        uiWebView.evaluateJavascript(jsCallback, null)
    }

    inner class EmaktabBridge {
        @JavascriptInterface
        fun loginEmaktab(login: String, password: String) {
            mainHandler.post {
                timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                currentAttemptId++
                val thisAttempt = currentAttemptId
                currentLogin = login
                currentPassword = password
                isAttempting = true
                loginSubmitted = false

                val cm = CookieManager.getInstance()
                cm.removeAllCookies {
                    if (!isAttempting || thisAttempt != currentAttemptId) return@removeAllCookies
                    cm.flush()
                    workerWebView.loadUrl("https://login.emaktab.uz/")
                }

                timeoutRunnable = Runnable {
                    finishAttempt(thisAttempt, false, "Kutish vaqti tugadi (20s)")
                }
                mainHandler.postDelayed(timeoutRunnable!!, 20000)
            }
        }

        @JavascriptInterface
        fun cancelLogin() {
            mainHandler.post {
                currentAttemptId++
                isAttempting = false
                timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                workerWebView.stopLoading()
            }
        }

        @JavascriptInterface
        fun saveExportFile(fileName: String, content: String): String {
            return try {
                val cleanName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!downloadsDir.exists()) {
                    downloadsDir.mkdirs()
                }
                val outFile = File(downloadsDir, cleanName)
                FileOutputStream(outFile).use { fos ->
                    fos.write(content.toByteArray(Charsets.UTF_8))
                    fos.flush()
                }
                "OK:${outFile.absolutePath}"
            } catch (e: Exception) {
                "ERR:${e.message ?: "Saqlashda xato"}"
            }
        }
    }
}
