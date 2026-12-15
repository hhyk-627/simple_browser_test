package com.tvmon.browser

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.http.SslError
import android.os.Build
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
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream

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

    // 순수 외부 광고 네트워크 도메인만 차단
    private val blockedHosts = hashSetOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adnxs.com", "popads.net", "popcash.net", "exoclick.com",
        "juicyads.com", "trafficjunky.com", "propellerads.com",
        "mgid.com", "taboola.com", "outbrain.com", "adsterra.com",
        "clickadu.com", "hilltopads.net", "ero-advertising.com",
        "mc.yandex.ru", "criteo.com"
    )

    // 상단 헤더(3선+TVMON+로그인) 숨김 + 배너 광고 숨김 + 하단 바(검색만 유지)
    private val instantCleanJs = """
        (function() {
            window.open = function() { return null; };

            const css = `
                header, nav, .header, #header, .navbar, .top-bar, .gnb,
                iframe[src*="doubleclick"], iframe[src*="googlesyndication"],
                .banner, #banner, .ad-banner, .top-banner, .bottom-banner,
                .popup, #popup, .layer-popup, .sponsor, #sponsor,
                img[src*=".gif"] {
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

                // 1. 플레이어 iframe에 Referer가 정상 전달되도록 보정
                document.querySelectorAll('iframe').forEach(ifr => {
                    if (ifr.getAttribute('referrerpolicy') === 'no-referrer') {
                        ifr.setAttribute('referrerpolicy', 'origin');
                    }
                });

                // 2. 상단 햄버거 버튼 + TVMON 로고 + 로그인 줄 숨김
                document.querySelectorAll('header, nav, div').forEach(el => {
                    if (el.dataset.tvmonChecked === '1') return;
                    if (el.querySelector('video') || el.querySelector('iframe') || el.querySelector('input')) return;
                    const rect = el.getBoundingClientRect();
                    if (rect.top >= 0 && rect.top < 90 && rect.height > 20 && rect.height < 95) {
                        const txt = (el.innerText || '').trim();
                        if ((txt.includes('로그인') && txt.length < 40) || txt.includes('TVMON')) {
                            el.style.setProperty('display', 'none', 'important');
                            el.dataset.tvmonChecked = '1';
                        }
                    }
                });

                // 3. 외부 광고 배너 이미지 숨김
                document.querySelectorAll('a[target="_blank"] img').forEach(img => {
                    const a = img.closest('a');
                    if (a && a.href && !a.href.includes('tvmon')) {
                        a.style.setProperty('display', 'none', 'important');
                    }
                });

                // 4. 하단 고정 탭에서 '영화, 드라마, 애니, 예능, 뉴토끼' 숨기고 '검색'만 유지
                const hideLabels = ['영화', '드라마', '애니', '예능', '뉴토끼'];
                document.querySelectorAll('a, button, li').forEach(el => {
                    if (el.dataset.navChecked === '1') return;
                    const rect = el.getBoundingClientRect();
                    if (rect.bottom > window.innerHeight - 100 && rect.height > 20 && rect.height < 85) {
                        const txt = (el.innerText || '').trim();
                        if (hideLabels.includes(txt)) {
                            el.style.setProperty('display', 'none', 'important');
                            el.dataset.navChecked = '1';
                        }
                    }
                });
            }

            if (document.documentElement) {
                applyClean();
                let timer = null;
                const observer = new MutationObserver(function() {
                    if (timer) return;
                    timer = setTimeout(function() {
                        timer = null;
                        applyClean();
                    }, 300);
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
        }, 600)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        // [핵심 1] X-Requested-With 앱 식별 헤더를 완전히 제거하여 일반 크롬과 동일하게 요청
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webView.settings, emptySet())
        }

        // [핵심 2] 실제 기기 크롬 버전을 유지하면서 WebView 표식(; wv)만 제거
        val cleanUa = WebSettings.getDefaultUserAgent(this)
            .replace("; wv", "")
            .replace(Regex("Version/\\d+\\.\\d+\\s+"), "")

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            loadsImagesAutomatically = true
            blockNetworkImage = false
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = cleanUa
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                offscreenPreRaster = true
            }
            // [핵심 3] WebView 세이프 브라우징 필터의 스트리밍 도메인 차단 해제
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = false
            }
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
                val host = request?.url?.host ?: return super.shouldInterceptRequest(view, request)
                if (isBlockedDomain(host)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream("".toByteArray()))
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
                }, 120)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
                view?.evaluateJavascript(instantCleanJs, null)
                view?.visibility = View.VISIBLE
            }

            // 플레이어 iframe 오류 발생 시 즉시 리로드 버튼 표시
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                val failedUrl = request?.url?.toString() ?: ""
                if (request?.isForMainFrame == false && failedUrl.contains("bunny-video")) {
                    val errDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        "${error?.description} (${error?.errorCode})"
                    } else {
                        "연결 지연"
                    }
                    val retryJs = """
                        (function() {
                            const ifr = document.querySelector('iframe[src*="bunny-video"]');
                            if (ifr && ifr.parentElement) {
                                ifr.parentElement.innerHTML = '<div style="background:#181818;color:#fff;padding:24px;text-align:center;border-radius:8px;">' +
                                    '<p style="color:#FFCC00;font-weight:bold;margin-bottom:8px;">플레이어 응답 지연 ($errDesc)</p>' +
                                    '<button onclick="location.reload()" style="background:#FFCC00;color:#000;border:none;padding:8px 18px;border-radius:6px;font-weight:bold;">다시 불러오기</button>' +
                                    '</div>';
                            }
                        })();
                    """.trimIndent()
                    view?.evaluateJavascript(retryJs, null)
                }
            }

            @SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.proceed()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                if (newProgress == 100) progressBar.visibility = View.GONE
            }

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                return false
            }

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
        val lower = host.lowercase()
        return blockedHosts.any { lower.contains(it) }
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
