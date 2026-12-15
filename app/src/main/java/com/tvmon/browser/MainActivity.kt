package com.tvmon.browser

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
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
            setSupportMultipleWindows(false) // 새 창 팝업 원천 차단
            javaScriptCanOpenWindowsAutomatically = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = "Mozilla/5.0 (Linux; Android 14; SM-S936B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }

        webView.webViewClient = object : WebViewClient() {

            // 1. 외부 광고 사이트로 강제 리다이렉트 차단
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                val host = request.url?.host ?: ""

                // tvmon 도메인 및 정상 스트리밍 플레이어 호스트만 허용
                if (host.contains("tvmon") || isAllowedVideoHost(host)) {
                    return false
                }

                // 광고 도메인 차단
                if (isBlockedDomain(host) || url.startsWith("intent://") || url.startsWith("market://")) {
                    return true
                }

                // 그 외 알 수 없는 외부 광고 링크 차단
                Toast.makeText(this@MainActivity, "외부 광고 이동 차단됨", Toast.LENGTH_SHORT).show()
                return true
            }

            // 2. 페이지 내 광고 스크립트/이미지 네트워크 요청 차단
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

            // 3. 페이지 로드 완료 후 배너 및 플로팅 광고 요소 DOM 제거
            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
                injectAdBlockScript()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                if (newProgress == 100) progressBar.visibility = View.GONE
            }

            // 팝업 창 생성 요청 차단
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                return false
            }

            // 동영상 전체화면 지원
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

    private fun isAllowedVideoHost(host: String): Boolean {
        // 영상 스트리밍 서버(CDN/플레이어) 도메인은 재생을 위해 허용
        val videoKeywords = listOf("cdn", "stream", "video", "player", "hls", "m3u8", "cloudfront", "akamai", "fastly")
        return videoKeywords.any { host.contains(it, ignoreCase = true) }
    }

    // 페이지 내 배너/팝업/투명 오버레이 광고 제거 스크립트
    private fun injectAdBlockScript() {
        val js = """
            (function() {
                window.open = function() { return null; };
                const adSelectors = [
                    'iframe[src*="ad"]', 'iframe[id*="ad"]',
                    'div[class*="banner"]', 'div[id*="banner"]',
                    'div[class*="popup"]', 'div[id*="popup"]',
                    'div[class*="ads"]', 'div[id*="ads"]',
                    'a[target="_blank"] img'
                ];
                function cleanAds() {
                    adSelectors.forEach(sel => {
                        document.querySelectorAll(sel).forEach(el => {
                            if (!el.closest('video') && !el.querySelector('video')) {
                                el.style.display = 'none';
                            }
                        });
                    });
                }
                cleanAds();
                setInterval(cleanAds, 1500);
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    // 사이트 내 카테고리 텍스트 메뉴를 찾아 이동하는 헬퍼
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
                // 현재 페이지에 메뉴가 없으면 홈으로 이동 후 탐색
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
