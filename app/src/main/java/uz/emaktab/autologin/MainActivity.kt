package uz.emaktab.autologin

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var uiWebView: WebView
    private lateinit var workerWebView: WebView
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentLogin = ""
    private var currentPassword = ""
    private var isAttempting = false
    private var loginSubmitted = false
    private var timeoutRunnable: Runnable? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 1. Orqa fonda eMaktabga kiruvchi yashirin WebView
        workerWebView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!isAttempting || url == null) return

                    // Agar login sahifasidan o'tib, asosiy sahifaga (feed / userfeed) kirgan bo'lsa
                    if (url.contains("emaktab.uz") && !url.contains("login.emaktab.uz")) {
                        finishAttempt(true, "eMaktabga muvaffaqiyatli kirdi")
                        return
                    }

                    // Login sahifasi yuklanganda formani to'ldirish
                    if (url.contains("login.emaktab.uz") && !loginSubmitted) {
                        loginSubmitted = true
                        val safeLogin = JSONObject.quote(currentLogin)
                        val safePass = JSONObject.quote(currentPassword)

                        val injectJs = """
                            (function() {
                                var loginEl = document.querySelector('input[name="login"], input#login, input[type="text"]');
                                var passEl = document.querySelector('input[name="password"], input#password, input[type="password"]');
                                var btnEl = document.querySelector('input[type="submit"], button[type="submit"]');
                                if (loginEl && passEl) {
                                    loginEl.focus();
                                    loginEl.value = $safeLogin;
                                    loginEl.dispatchEvent(new Event('input', { bubbles: true }));
                                    passEl.focus();
                                    passEl.value = $safePass;
                                    passEl.dispatchEvent(new Event('input', { bubbles: true }));
                                    setTimeout(function() {
                                        if (btnEl) { btnEl.click(); }
                                        else if (loginEl.form) { loginEl.form.submit(); }
                                    }, 350);
                                    return "SUBMITTED";
                                }
                                return "NO_FORM";
                            })();
                        """.trimIndent()

                        view?.evaluateJavascript(injectJs) { res ->
                            if (res != null && res.contains("NO_FORM")) {
                                finishAttempt(false, "Login formasi topilmadi")
                            }
                        }
                    } else if (url.contains("login.emaktab.uz") && loginSubmitted) {
                        // Forma yuborilgandan keyin yana login sahifasida qolgan bo'lsa — xatolikni tekshirish
                        mainHandler.postDelayed({
                            if (!isAttempting) return@postDelayed
                            view?.evaluateJavascript(
                                "(function(){ return document.body ? document.body.innerText : ''; })();"
                            ) { text ->
                                val lower = (text ?: "").lowercase()
                                when {
                                    lower.contains("noto‘g‘ri") || lower.contains("неверн") || lower.contains("xato") || lower.contains("ошибк") ->
                                        finishAttempt(false, "Login yoki parol noto'g'ri")
                                    lower.contains("captcha") || lower.contains("капча") ->
                                        finishAttempt(false, "Captcha himoyasi chiqdi")
                                    else ->
                                        finishAttempt(false, "Kirish tasdiqlanmadi")
                                }
                            }
                        }, 1200)
                    }
                }
            }
        }

        // 2. Asosiy interfeys WebView
        uiWebView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(EmaktabBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/index.html")
        }

        setContentView(uiWebView)
    }

    private fun finishAttempt(success: Boolean, message: String) {
        if (!isAttempting) return
        isAttempting = false
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        workerWebView.stopLoading()

        val jsCallback = "if (window.onNativeLoginResult) { window.onNativeLoginResult($success, ${JSONObject.quote(message)}); }"
        uiWebView.evaluateJavascript(jsCallback, null)
    }

    inner class EmaktabBridge {
        @JavascriptInterface
        fun loginEmaktab(login: String, password: String) {
            mainHandler.post {
                timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                currentLogin = login
                currentPassword = password
                isAttempting = true
                loginSubmitted = false

                // Har bir yangi akkaunt uchun eski sessiya (cookie) ni tozalash
                val cm = CookieManager.getInstance()
                cm.removeAllCookies {
                    cm.flush()
                    workerWebView.loadUrl("https://login.emaktab.uz/")
                }

                // 15 soniya ichida javob kelmasa timeout berish
                timeoutRunnable = Runnable {
                    finishAttempt(false, "Kutish vaqti tugadi (internet sekin)")
                }
                mainHandler.postDelayed(timeoutRunnable!!, 15000)
            }
        }

        @JavascriptInterface
        fun cancelLogin() {
            mainHandler.post {
                isAttempting = false
                timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                workerWebView.stopLoading()
            }
        }
    }

    override fun onBackPressed() {
        if (this::uiWebView.isInitialized && uiWebView.canGoBack()) {
            uiWebView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}
