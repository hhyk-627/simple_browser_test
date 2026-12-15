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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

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
    private lateinit var cleanUa: String
    private lateinit var okHttpClient: OkHttpClient

    // 순수 외부 광고 네트워크 도메인 차단 목록
    private val blockedHosts = hashSetOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adnxs.com", "popads.net", "popcash.net", "exoclick.com",
        "juicyads.com", "trafficjunky.com", "propellerads.com",
        "mgid.com", "taboola.com", "outbrain.com", "adsterra.com",
        "clickadu.com", "hilltopads.net", "ero-advertising.com",
        "mc.yandex.ru", "criteo.com"
    )

    // 상단 헤더 숨김 + 가로형 배너 및 배너 그리드 빈 칸 완전 접기 + 하단 바(검색만 유지)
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

            function hideBannerAndCell(img) {
                if (!img || img.closest('video')) return;
                img.style.setProperty('display', 'none', 'important');

                const a = img.closest('a');
                if (a && !a.querySelector('video') && (a.innerText || '').trim().length < 15) {
                    a.style.setProperty('display', 'none', 'important');
                }

                // 배너를 담고 있는 그리드 칸(div/li)까지 함께 숨겨 빈 공백 제거
                const cell = (a || img).parentElement;
                if (cell && (cell.tagName === 'DIV' || cell.tagName === 'LI')) {
                    const txt = (cell.innerText || '').trim();
                    if (txt.length < 15 && !cell.querySelector('video') && !cell.querySelector('iframe') && !cell.querySelector('input')) {
                        cell.style.setProperty('display', 'none', 'important');
                    }
                }
            }

            function applyClean() {
                const targetParent = document.head || document.documentElement;
                if (targetParent && !document.getElementById('tvmon-clean-style')) {
                    const style = document.createElement('style');
                    style.id = 'tvmon-clean-style';
                    style.textContent = css;
                    targetParent.appendChild(style);
                }

                // 1. 상단 햄버거 버튼 + TVMON 로고 + 로그인 줄 숨김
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

                // 2. 도박/홍보 배너 감지 (가로/세로 비율 >= 2.15인 가로형 배너, GIF, 광고 키워드)
                // (참고: 드라마/영화 포스터는 세로형 ~0.7, 회차 썸네일은 16:9 = 1.77이므로 영향 없음)
                document.querySelectorAll('img').forEach(img => {
                    if (img.closest('video') || img.dataset.bannerChecked === '1') return;
                    const src = (img.src || '').toLowerCase();
                    const alt = (img.alt || '').toLowerCase();
                    const a = img.closest('a');
                    const href = a ? (a.href || '').toLowerCase() : '';

                    const isGif = src.includes('.gif');
                    const isAdKeyword = /(banner|sponsor|casino|bet|slot|promo|partner|\/ad\/|_ad|ad_)/.test(src + ' ' + alt + ' ' + href);
                    const isExternalLink = a && href.startsWith('http') && !href.includes('tvmon') && !href.includes('tmdb');

                    if (isGif || isAdKeyword || isExternalLink) {
                        img.dataset.bannerChecked = '1';
                        hideBannerAndCell(img);
                        return;
                    }

                    if (img.complete && img.naturalWidth > 120 && img.naturalHeight > 20) {
                        img.dataset.bannerChecked = '1';
                        if (img.naturalWidth / img.naturalHeight >= 2.15) {
                            hideBannerAndCell(img);
                        }
                    } else if (!img.complete) {
                        img.addEventListener('load', function() {
                            img.dataset.bannerChecked = '1';
                            if (img.naturalWidth > 120 && img.naturalHeight > 20 && (img.naturalWidth / img.naturalHeight >= 2.15)) {
                                hideBannerAndCell(img);
                            }
                        }, { once: true });
                    }
                });

                // 3. 배너가 사라진 뒤 남은 빈 상단 박스 접기
                document.querySelectorAll('div, ul, section').forEach(box => {
                    if (box.querySelector('video') || box.querySelector('iframe') || box.querySelector('input') || box.querySelector('svg')) return;
                    const rect = box.getBoundingClientRect();
                    if (rect.height > 40 && rect.height < 650 && (box.innerText || '').trim().length === 0) {
                        const visibleImgs = Array.from(box.querySelectorAll('img')).filter(i => i.offsetParent !== null && i.offsetHeight > 10);
                        if (visibleImgs.length === 0) {
                            box.style.setProperty('display', 'none', 'important');
                        }
                    }
                });

                // 4. 지연 로딩(Lazy-load) 썸네일 즉시 활성화
                document.querySelectorAll('img[data-src], img[data-original], img[data-lazy]').forEach(img => {
                    const realSrc = img.getAttribute('data-src') || img.getAttribute('data-original') || img.getAttribute('data-lazy');
                    if (realSrc && (!img.src || img.src.startsWith('data:') || img.src.includes('loading'))) {
                        img.src = realSrc;
                    }
                });

                // 5. 하단 고정 탭에서 '영화, 드라마, 애니, 예능, 뉴토끼' 숨기고 '검색'만 유지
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
                    }, 200);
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

        initDoHClient()
        setupWebView()
        setupButtons()
        setupBackNavigation()

        webView.loadUrl(baseUrl, mapOf("Referer" to baseUrl))
    }

    // 휴대폰 프라이빗 DNS 설정 없이 앱 자체에서 Cloudflare DoH(1.1.1.1)로 통신하는 네트워크 클라이언트
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun initDoHClient() {
        val trustAllCerts = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, trustAllCerts, SecureRandom())

        val bootstrapClient = OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustAllCerts[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        val dohDns = DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("1.1.1.1"),
                InetAddress.getByName("1.0.0.1"),
                InetAddress.getByName("8.8.8.8"),
                InetAddress.getByName("8.8.4.4")
            )
            .build()

        okHttpClient = bootstrapClient.newBuilder()
            .dns(dohDns)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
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

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webView.settings, emptySet())
        }

        cleanUa = WebSettings.getDefaultUserAgent(this)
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

            // 모든 GET 요청을 내장 DoH(1.1.1.1) + Referer 보장 클라이언트로 처리하여 차단 우회
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                val scheme = uri.scheme?.lowercase() ?: return null
                if (scheme != "http" && scheme != "https") return null

                val host = uri.host ?: return null
                if (isBlockedDomain(host)) {
                    return WebResourceResponse("text/plain", "utf-8", 200, "OK", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }

                if (!request.method.equals("GET", ignoreCase = true)) {
                    return null
                }

                val urlStr = uri.toString()
                return try {
                    val reqBuilder = Request.Builder().url(urlStr).get()
                    var hasReferer = false
                    var hasUserAgent = false

                    request.requestHeaders?.forEach { (key, value) ->
                        if (key.equals("Referer", ignoreCase = true)) hasReferer = true
                        if (key.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                        if (!key.equals("X-Requested-With", ignoreCase = true)) {
                            reqBuilder.header(key, value)
                        }
                    }

                    if (!hasUserAgent) reqBuilder.header("User-Agent", cleanUa)
                    if (!hasReferer) reqBuilder.header("Referer", baseUrl)

                    val cookies = CookieManager.getInstance().getCookie(urlStr)
                    if (!cookies.isNullOrEmpty()) {
                        reqBuilder.header("Cookie", cookies)
                    }

                    val response = okHttpClient.newCall(reqBuilder.build()).execute()

                    response.headers("Set-Cookie").forEach { setCookie ->
                        CookieManager.getInstance().setCookie(urlStr, setCookie)
                    }

                    val body = response.body ?: return null
                    val mediaType = body.contentType()
                    val mimeType = if (mediaType != null) "${mediaType.type}/${mediaType.subtype}" else guessMimeType(urlStr)
                    val encoding = mediaType?.charset()?.name()

                    val respHeaders = mutableMapOf<String, String>()
                    for (i in 0 until response.headers.size) {
                        val name = response.headers.name(i)
                        val value = response.headers.value(i)
                        if (!name.equals("X-Frame-Options", ignoreCase = true) &&
                            !name.equals("Content-Security-Policy", ignoreCase = true)) {
                            respHeaders[name] = value
                        }
                    }
                    if (!respHeaders.keys.any { it.equals("Access-Control-Allow-Origin", ignoreCase = true) }) {
                        respHeaders["Access-Control-Allow-Origin"] = "*"
                    }

                    val statusCode = response.code
                    val reasonPhrase = response.message.ifBlank { getDefaultReasonPhrase(statusCode) }

                    WebResourceResponse(mimeType, encoding, statusCode, reasonPhrase, respHeaders, body.byteStream())
                } catch (e: Exception) {
                    null
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                progressBar.visibility = View.VISIBLE
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                view?.evaluateJavascript(instantCleanJs, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
                view?.evaluateJavascript(instantCleanJs, null)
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

    private fun guessMimeType(url: String): String {
        val lower = url.substringBefore('?').lowercase()
        return when {
            lower.endsWith(".m3u8") -> "application/vnd.apple.mpegurl"
            lower.endsWith(".ts") -> "video/mp2t"
            lower.endsWith(".mp4") -> "video/mp4"
            lower.endsWith(".js") -> "application/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            else -> "text/html"
        }
    }

    private fun getDefaultReasonPhrase(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        304 -> "Not Modified"
        403 -> "Forbidden"
        404 -> "Not Found"
        else -> "OK"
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
            val headers = mapOf("Referer" to baseUrl)
            if (targetUrl.startsWith("http")) {
                webView.loadUrl(targetUrl, headers)
            } else {
                webView.loadUrl(baseUrl, headers)
                webView.postDelayed({
                    webView.evaluateJavascript(script) { retryResult ->
                        val retryUrl = retryResult?.trim('"') ?: ""
                        if (retryUrl.startsWith("http")) {
                            webView.loadUrl(retryUrl, headers)
                        }
                    }
                }, 1500)
            }
        }
    }

    private fun setupButtons() {
        val headers = mapOf("Referer" to baseUrl)
        btnHome.setOnClickListener {
            highlightTab(btnHome)
            webView.loadUrl(baseUrl, headers)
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
