package com.tvmon.browser

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Message
import android.view.View
import android.webkit.*
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var topMenuScroll: HorizontalScrollView
    private lateinit var bottomBar: LinearLayout

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private val baseUrl = "https://tvmon1.com/"

    // 주요 광고 및 트래커 도메인 차단 목록
    private val blockedHosts = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adnxs.com", "popads.net", "popcash.net", "exoclick.com",
        "juicyads.com", "trafficjunky.com", "propellerads.com",
        "mgid.com", "taboola.com", "outbrain.com", "adsterra.com",
        "clickadu.com", "hilltopads.net", "ero-advertising.com",
        "mc.yandex.ru", "kakao.com/ad", "criteo.com"
    )

    // 페이지 시작 즉시 주입할 사전 광고 숨김 CSS + MutationObserver 스크립트
    private val instantAdBlockJs = """
        (function() {
            window.open = function() { return null; };

            const css = `
                iframe[src*="ad"], iframe[id*="ad"],
                div[class*="banner"], div[id*="banner"],
                div[class*="popup"], div[id*="popup"],
                div[class*="ads"], div[id*="ads"],
                div[class*="sponsor"], div[id*="sponsor"],
                div[class*="float"], div[id*="float"],
                a[target="_blank"] > img,
                img[src*="banner"], img[src*="/ad/"], img[src*="_ad"] {
                    display: none !important;
                    visibility: hidden !important;
                    height: 0 !important;
                    max-height: 0 !important;
                    overflow: hidden !important;
                    pointer-events: none !important;
                }
            `;

            function applyStyle() {
                if (!document.getElementById('tvmon-adblock-style')) {
                    const style = document.createElement('style');
                    style.id = 'tvmon-adblock-style';
                    style.textContent = css;
                    (document.head || document.documentElement).appendChild(style);
                }
            }

            applyStyle();

            // DOM이 새로 추가될 때마다 0.01초 단위로 즉시 감시하여 제거
            const observer = new MutationObserver(function() {
                applyStyle();
                document.querySelectorAll('a[target="_blank"] img').forEach(img => {
                    const anchor = img.closest('a');
                    if (anchor && !anchor.closest('video')) {
                        anchor.style.setProperty('display', 'none', 'important');
                    }
                });
            });

            observer.observe(document.documentElement, {
                childList: true,
                subtree: true
            });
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

        setupWebView()
        setupButtons()
        setupBackNavigation()

        webView.loadUrl(baseUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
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

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                val host = request.url?.host ?: ""

                if (host.contains("tvmon") || isAllowedVideoHost(host)) {
                    return false
                }

                if (isBlockedDomain(host) || url.startsWith("intent://") || url.startsWith("market://")) {
                    return true
                }

                Toast.makeText(this@MainActivity, "외부 광고 이동 차단됨", Toast.LENGTH_SHORT).show()
                return true
            }

            // 네트워크 레벨에서 광고 도메인 + 배너 이미지 URL 사전 차단
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString()?.lowercase() ?: return super.shouldInterceptRequest(view, request)
                val host = request.url?.host ?: ""

                if (isBlockedDomain(host) || isBannerAssetUrl(url)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream("".toByteArray()))
                }
                return super.shouldInterceptRequest(view, request)
            }

            // 페이지가 그려지기 시작하는 시점에 즉시 CSS 스타일 주입
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                progressBar.visibility = View.VISIBLE
                view?.evaluateJavascript(instantAdBlockJs, null)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                view?.evaluateJavascript(instantAdBlockJs, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
                view?.evaluateJavascript(instantAdBlockJs, null)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                // 로딩 도중에도 돔이 생성될 때마다 즉시 차단 스타일 적용
                if (newProgress in 10..90) {
                    view?.evaluateJavascript(instantAdBlockJs, null)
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

    private fun isBannerAssetUrl(url: String): Boolean {
        // 영상 스트리밍/포스터 썸네일은 제외하고 배너성 경로만 차단
        if (url.contains("thumb") || url.contains("poster") || url.contains("m3u8") || url.contains(".ts")) {
            return false
        }
        val bannerKeywords = listOf("/banner", "banner_", "_banner", "/ads/", "/ad/", "popup", "sponsor")
        return bannerKeywords.any { url.contains(it) }
    }

    private fun isAllowedVideoHost(host: String): Boolean {
        val videoKeywords = listOf("cdn", "stream", "video", "player", "hls", "m3u8", "cloudfront", "akamai", "fastly")
        return videoKeywords.any { host.contains(it, ignoreCase = true) }
    }

    private fun navigateToCategory(categoryName: String) {
        val script = """
            (function() {
                const links = Array.from(document.querySelectorAll('a, button, li, span'));
                const target = links.find(el => el.textContent && el.textContent.trim() === '$categoryName');
                if (target) {
                    target.click();
                    return 'CLICKED';
                }
                return 'NOT_FOUND';
            })();
        """.trimIndent()

        webView.evaluateJavascript(script) { result ->
            if (result != "\"CLICKED\"") {
                webView.loadUrl(baseUrl)
                webView.postDelayed({
                    webView.evaluateJavascript(script, null)
                }, 1500)
            }
        }
    }

    private fun setupButtons() {
        findViewById<Button>(R.id.btnHome).setOnClickListener { webView.loadUrl(baseUrl) }
        findViewById<Button>(R.id.btnMovie).setOnClickListener { navigateToCategory("영화") }
        findViewById<Button>(R.id.btnDrama).setOnClickListener { navigateToCategory("방송 프로그램") }
        findViewById<Button>(R.id.btnAnime).setOnClickListener { navigateToCategory("애니메이션") }
        findViewById<Button>(R.id.btnClassic).setOnClickListener { navigateToCategory("추억의 자료") }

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
