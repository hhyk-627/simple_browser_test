package com.tvmon.browser

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Message
import android.view.View
import android.webkit.*
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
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

    // 순수 광고 네트워크 도메인만 차단 (스트리밍 플레이어 서버는 차단하지 않음)
    private val blockedHosts = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adnxs.com", "popads.net", "popcash.net", "exoclick.com",
        "juicyads.com", "trafficjunky.com", "propellerads.com",
        "mgid.com", "taboola.com", "outbrain.com", "adsterra.com",
        "clickadu.com", "hilltopads.net", "ero-advertising.com",
        "mc.yandex.ru", "criteo.com"
    )

    // 사이트 자체 상단 헤더(3선 버튼, TVMON 로고, 로그인) + 배너 광고 즉시 숨김 CSS/JS
    private val instantCleanJs = """
        (function() {
            window.open = function() { return null; };

            const css = `
                /* 사이트 자체 상단 바(3선 메뉴, TVMON 로고, 로그인) 숨김 */
                header, nav, .header, #header, .navbar, .top-bar, .gnb,
                a[href*="login"], a[href*="signin"], button[class*="menu"],

                /* 배너 및 팝업 광고 숨김 */
                iframe[src*="ad"], iframe[id*="ad"],
                div[class*="banner"], div[id*="banner"],
                div[class*="popup"], div[id*="popup"],
                div[class*="ads"], div[id*="ads"],
                div[class*="sponsor"], div[id*="sponsor"],
                a[target="_blank"] > img {
                    display: none !important;
                    visibility: hidden !important;
                    height: 0 !important;
                    max-height: 0 !important;
                    overflow: hidden !important;
                    pointer-events: none !important;
                }
            `;

            function applyStyle() {
                if (!document.getElementById('tvmon-clean-style')) {
                    const style = document.createElement('style');
                    style.id = 'tvmon-clean-style';
                    style.textContent = css;
                    (document.head || document.documentElement).appendChild(style);
                }

                // 상단 로고/로그인/3선 버튼이 포함된 최상단 고정 박스 추가 탐색 후 숨김
                document.querySelectorAll('header, nav, div').forEach(el => {
                    const text = el.innerText || '';
                    if (el.offsetHeight > 0 && el.offsetHeight < 90 &&
                        text.includes('로그인') && !el.querySelector('video')) {
                        el.style.setProperty('display', 'none', 'important');
                    }
                });
            }

            applyStyle();

            const observer = new MutationObserver(function() {
                applyStyle();
            });

            if (document.documentElement) {
                observer.observe(document.documentElement, { childList: true, subtree: true });
            }
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

        // 시작 시 '홈' 탭을 노란색으로 활성화
        highlightTab(btnHome)

        setupWebView()
        setupButtons()
        setupBackNavigation()

        webView.loadUrl(baseUrl)
    }

    // 선택한 탭만 노란색(#FFCC00), 나머지는 흰색(#FFFFFF)으로 변경
    private fun highlightTab(selectedButton: Button) {
        categoryButtons.forEach { button ->
            if (button == selectedButton) {
                button.setTextColor(Color.parseColor("#FFCC00"))
            } else {
                button.setTextColor(Color.parseColor("#FFFFFF"))
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = "Mozilla/5.0 (Linux; Android 14; SM-S936B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }

        webView.webViewClient = object : WebViewClient() {

            // 외부 스트리밍 플레이어 iframe 로딩을 막지 않고, 명백한 광고/앱설치 유도만 차단
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                val host = request.url?.host ?: ""

                if (isBlockedDomain(host) || url.startsWith("intent://") || url.startsWith("market://")) {
                    return true
                }
                return false
            }

            // 광고 도메인만 네트워크 차단 (썸네일/전체회차/플레이어 JS는 정상 통과)
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val host = request?.url?.host ?: return super.shouldInterceptRequest(view, request)
                if (isBlockedDomain(host)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream("".toByteArray()))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                progressBar.visibility = View.VISIBLE
                view?.evaluateJavascript(instantCleanJs, null)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                view?.evaluateJavascript(instantCleanJs, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
                view?.evaluateJavascript(instantCleanJs, null)
            }

            // 일시적 네트워크 지연으로 에러 페이지가 뜨면 1회 자동 재시도
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    view?.postDelayed({ view.reload() }, 1000)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                if (newProgress in 15..90) {
                    view?.evaluateJavascript(instantCleanJs, null)
                }
                if (newProgress == 100) progressBar.visibility = View.GONE
            }

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                return false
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

    // 숨겨진 모바일 메뉴 내부의 <a> 태그에서 실제 href URL을 추출해 직접 이동
    private fun navigateToCategory(categoryName: String, fallbackKeywords: List<String>) {
        val keywordsJson = fallbackKeywords.joinToString(",") { "\"$it\"" }
        val script = """
            (function() {
                const keywords = [$keywordsJson];
                const anchors = Array.from(document.querySelectorAll('a[href]'));

                // 1순위: 텍스트가 정확히 일치하는 <a> 태그의 href 추출
                for (const a of anchors) {
                    const txt = (a.textContent || '').replace(/\s+/g, ' ').trim();
                    if (txt === '$categoryName' && a.href && !a.href.endsWith('#') && !a.href.startsWith('javascript')) {
                        return a.href;
                    }
                }

                // 2순위: 키워드가 포함된 메뉴 <a> 태그의 href 추출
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
                webView.loadUrl(targetUrl)
            } else {
                // 현재 페이지에서 못 찾으면 홈으로 이동 후 재탐색
                webView.loadUrl(baseUrl)
                webView.postDelayed({
                    webView.evaluateJavascript(script) { retryResult ->
                        val retryUrl = retryResult?.trim('"') ?: ""
                        if (retryUrl.startsWith("http")) {
                            webView.loadUrl(retryUrl)
                        }
                    }
                }, 1500)
            }
        }
    }

    private fun setupButtons() {
        btnHome.setOnClickListener {
            highlightTab(btnHome)
            webView.loadUrl(baseUrl)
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
