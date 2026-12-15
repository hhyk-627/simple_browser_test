package com.tvmon.browser

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.http.SslError
import android.os.Bundle
import android.os.Message
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var topMenuScroll: HorizontalScrollView
    private lateinit var bottomBar: LinearLayout

    private lateinit var btnHome: Button
    private lateinit var btnMovie: Button
    private lateinit var btnDrama: Button
    private lateinit var btnAnime: Button
    private lateinit var btnClassic: Button
    private lateinit var categoryButtons: List<Button>

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private val baseUrl = "https://tvmon1.com/"
    private val mobileUserAgent =
        "Mozilla/5.0 (Linux; Android 14; SM-S936B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    // 순수 외부 광고 네트워크 도메인만 차단 (스트리밍/CDN 서버는 절대 차단하지 않음)
    private val blockedHosts = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adnxs.com", "popads.net", "popcash.net", "exoclick.com",
        "juicyads.com", "trafficjunky.com", "propellerads.com",
        "mgid.com", "taboola.com", "outbrain.com", "adsterra.com",
        "clickadu.com", "hilltopads.net", "ero-advertising.com",
        "mc.yandex.ru", "criteo.com"
    )

    // 상단 헤더(3선+TVMON) 제거 + 배너 광고 제거 + 하단 바(검색만 남김) 정리 스크립트
    private val instantCleanJs = """
        (function() {
            window.open = function() { return null; };

            const css = `
                header, nav, .header, #header, .navbar, .top-bar, .gnb,
                iframe[src*="doubleclick"], iframe[src*="googlesyndication"],
                .banner, #banner, .ad-banner, .top-banner, .bottom-banner,
                .popup, #popup, .layer-popup, .sponsor, #sponsor,
                a[target="_blank"] > img {
                    display: none !important;
                }
            `;

            function applyClean() {
                const targetParent = document.head || document.documentElement;
                if (targetParent && !document.getElementById('tvmon-clean-style')) {
                    const style = document.createElement('style');
                    style.id = 'tvmon-clean-style';
                    style.textContent = css;
                    targetParent.appendChild(style);
                }

                // 1. 상단 3선 버튼 + TVMON 로고 줄만 핀포인트 숨김
                document.querySelectorAll('header, nav, div').forEach(el => {
                    if (el.querySelector('video') || el.querySelector('iframe') || el.querySelector('input')) return;
                    const rect = el.getBoundingClientRect();
                    if (rect.top >= 0 && rect.top < 75 && rect.height > 25 && rect.height < 85) {
                        const txt = (el.innerText || '').trim();
                        if (txt === 'TVMON' || txt === 'TVMON 로그인' || txt.startsWith('TVMON')) {
                            el.style.setProperty('display', 'none', 'important');
                        }
                    }
                });

                // 2. 하단 고정 탭에서 '영화, 드라마, 애니, 예능, 뉴토끼' 링크만 숨김 ('검색'만 유지)
                const hideLabels = ['영화', '드라마', '애니', '예능', '뉴토끼'];
                document.querySelectorAll('a, button, li').forEach(el => {
                    const rect = el.getBoundingClientRect();
                    if (rect.bottom > window.innerHeight - 100 && rect.height > 20 && rect.height < 85) {
                        const txt = (el.innerText || '').trim();
                        if (hideLabels.includes(txt)) {
                            el.style.setProperty('display', 'none', 'important');
                        }
                    }
                });

                // 3. 외부 광고 배너 링크 숨김
                document.querySelectorAll('a[target="_blank"]').forEach(a => {
                    if (a.querySelector('img') && !a.href.includes('tvmon')) {
                        a.style.setProperty('display', 'none', 'important');
                    }
                });
            }

            if (document.documentElement) {
                applyClean();
                const observer = new MutationObserver(function() {
                    applyClean();
                });
                observer.observe(document.documentElement, { childList: true, subtree: true });
            } else {
                document.addEventListener('DOMContentLoaded', applyClean);
            }
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 영상 시청 중 화면 자동 꺼짐 방지
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        topMenuScroll = findViewById(R.id.topMenuScroll)
        bottomBar = findViewById(R.id.bottomBar)

        btnHome = findViewById(R.id.btnHome)
        btnMovie = findViewById(R.id.btnMovie)
        btnDrama = findViewById(R.id.btnDrama)
        btnAnime = findViewById(R.id.btnAnime)
        btnClassic = findViewById(R.id.btnClassic)
        categoryButtons = listOf(btnHome, btnMovie, btnDrama, btnAnime, btnClassic)

        highlightTab(btnHome)

        setupWebView()
        setupButtons()
        setupBackNavigation()

        loadUrlSmoothly(baseUrl)
    }

    private fun highlightTab(selectedButton: Button) {
        categoryButtons.forEach { button ->
            if (button == selectedButton) {
                button.setTextColor(Color.parseColor("#FFCC00"))
            } else {
                button.setTextColor(Color.parseColor("#FFFFFF"))
            }
        }
    }

    private fun loadUrlSmoothly(url: String) {
        webView.visibility = View.INVISIBLE
        val headers = mapOf("Referer" to baseUrl)
        webView.loadUrl(url, headers)
        webView.postDelayed({
            if (webView.visibility != View.VISIBLE) {
                webView.evaluateJavascript(instantCleanJs, null)
                webView.visibility = View.VISIBLE
            }
        }, 800)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        // 동영상 하드웨어 디코딩 강제 활성화
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = mobileUserAgent
        }

        webView.webViewClient = object : WebViewClient() {

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                val host = request.url?.host ?: ""

                if (isBlockedDomain(host) || url.startsWith("intent://") || url.startsWith("market://")) {
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val urlStr = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                val host = request.url?.host ?: return super.shouldInterceptRequest(view, request)

                // 1. 순수 광고 도메인 차단
                if (isBlockedDomain(host)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream("".toByteArray()))
                }

                // 2. 스트리밍 플레이어 페이지(bunny-video 등) 요청 시 Referer 헤더를 강제 부착하여 서버 거부 방지
                if (host.contains("bunny-video") || urlStr.contains("/v/")) {
                    try {
                        val conn = URL(urlStr).openConnection() as HttpURLConnection
                        conn.requestMethod = "GET"
                        conn.setRequestProperty("User-Agent", mobileUserAgent)
                        conn.setRequestProperty("Referer", baseUrl)
                        conn.setRequestProperty("Origin", "https://tvmon1.com")
                        conn.connectTimeout = 8000
                        conn.readTimeout = 8000
                        val contentType = conn.contentType ?: "text/html"
                        val mimeType = contentType.substringBefore(";").trim()
                        val encoding = if (contentType.contains("charset=")) {
                            contentType.substringAfter("charset=").trim()
                        } else {
                            "UTF-8"
                        }
                        return WebResourceResponse(mimeType, encoding, conn.inputStream)
                    } catch (e: Exception) {
                        // 실패 시 기본 WebView 처리로 폴백
                    }
                }

                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                progressBar.visibility = View.VISIBLE
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                view?.evaluateJavascript(instantCleanJs, null)
                view?.postDelayed({
                    view.evaluateJavascript(instantCleanJs, null)
                    view.visibility = View.VISIBLE
                }, 100)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
                view?.evaluateJavascript(instantCleanJs, null)
                view?.visibility = View.VISIBLE
            }

            @SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.proceed()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                if (newProgress in 20..95) {
                    view?.evaluateJavascript(instantCleanJs, null)
                }
                if (newProgress == 100) progressBar.visibility = View.GONE
            }

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                return false
            }

            // 미디어/DRM 재생 권한 요청 자동 승인
            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.addView(view)
                fullscreenContainer.visibility = View.VISIBLE
                webView.visibility = View.GONE
                topMenuScroll.visibility = View.GONE
                bottomBar.visibility = View.GONE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }

            override fun onHideCustomView() {
                if (customView == null) return
                fullscreenContainer.removeView(customView)
                customView = null
                fullscreenContainer.visibility = View.GONE
                customViewCallback?.onCustomViewHidden()
                webView.visibility = View.VISIBLE
                topMenuScroll.visibility = View.VISIBLE
                bottomBar.visibility = View.VISIBLE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    private fun isBlockedDomain(host: String): Boolean {
        return blockedHosts.any { host.contains(it, ignoreCase = true) }
    }

    private fun navigateToCategory(categoryName: String, fallbackKeywords: List<String>) {
        val keywordsJson = fallbackKeywords.joinToString(",") { "\"$it\"" }
        val script = """
            (function() {
                const keywords = [$keywordsJson];
                const anchors = Array.from(document.querySelectorAll('a[href]'));

                for (const a of anchors) {
                    const txt = (a.textContent || '').replace(/\s+/g, ' ').trim();
                    if (txt === '$categoryName' && a.href && !a.href.endsWith('#') && !a.href.startsWith('javascript')) {
                        return a.href;
                    }
                }

                for (const a of anchors) {
                    const txt = (a.textContent || '').replace(/\s+/g, ' ').trim();
                    if (keywords.some(k => txt.includes(k)) && a.href && !a.href.endsWith('#') && !a.href.startsWith('javascript')) {
                        return a.href;
                    }
                }
                return '';
            })();
        """.trimIndent()

        webView.evaluateJavascript(script) { rawResult ->
            val targetUrl = rawResult?.trim('"') ?: ""
            if (targetUrl.startsWith("http")) {
                loadUrlSmoothly(targetUrl)
            } else {
                loadUrlSmoothly(baseUrl)
                webView.postDelayed({
                    webView.evaluateJavascript(script) { retryResult ->
                        val retryUrl = retryResult?.trim('"') ?: ""
                        if (retryUrl.startsWith("http")) {
                            loadUrlSmoothly(retryUrl)
                        }
                    }
                }, 1500)
            }
        }
    }

    private fun setupButtons() {
        btnHome.setOnClickListener {
            highlightTab(btnHome)
            loadUrlSmoothly(baseUrl)
        }
        btnMovie.setOnClickListener {
            highlightTab(btnMovie)
            navigateToCategory("영화", listOf("영화"))
        }
        btnDrama.setOnClickListener {
            highlightTab(btnDrama)
            navigateToCategory("방송 프로그램", listOf("방송", "드라마", "예능"))
        }
        btnAnime.setOnClickListener {
            highlightTab(btnAnime)
            navigateToCategory("애니메이션", listOf("애니"))
        }
        btnClassic.setOnClickListener {
            highlightTab(btnClassic)
            navigateToCategory("추억의 자료", listOf("추억"))
        }

        findViewById<Button>(R.id.btnBack).setOnClickListener {
            if (webView.canGoBack()) webView.goBack()
        }
        findViewById<Button>(R.id.btnForward).setOnClickListener {
            if (webView.canGoForward()) webView.goForward()
        }
        findViewById<Button>(R.id.btnRefresh).setOnClickListener {
            webView.reload()
        }
    }

    override fun onPause() {
        super.onPause()
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    webView.webChromeClient?.onHideCustomView()
                } else if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }
}
