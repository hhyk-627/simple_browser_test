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
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import okhttp3.CipherSuite
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.TlsVersion
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.util.concurrent.TimeUnit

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
    private var chromeMajorVersion = "126"
    private lateinit var okHttpClient: OkHttpClient
    private var useDoHForMainSite = false

    private var pendingCategoryName: String? = null
    private var pendingCategoryKeywords: List<String>? = null

    private val blockedHosts = hashSetOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adnxs.com", "popads.net", "popcash.net", "exoclick.com",
        "juicyads.com", "trafficjunky.com", "propellerads.com",
        "mgid.com", "taboola.com", "outbrain.com", "adsterra.com",
        "clickadu.com", "hilltopads.net", "ero-advertising.com",
        "mc.yandex.ru", "criteo.com"
    )

    // 상단 헤더 숨김 + 홈/시청페이지 모든 배너 광고 제거 + 하단 바(검색만 유지)
    private val instantCleanJs = """
        (function() {
            window.open = function() { return null; };

            const css = `
                header, nav, .header, #header, .navbar, .top-bar, .gnb,
                iframe[src*="doubleclick"], iframe[src*="googlesyndication"],
                .banner, #banner, .ad-banner, .top-banner, .bottom-banner, .mid-banner,
                .popup, #popup, .layer-popup, .sponsor, #sponsor,
                a[rel*="nofollow"], a[rel*="sponsored"],
                img[src*=".gif"] {
                    display: none !important;
                }
            `;

            function hideBannerAndCell(el) {
                if (!el || el.closest('video') || el.closest('iframe')) return;
                el.style.setProperty('display', 'none', 'important');

                const a = el.tagName === 'A' ? el : el.closest('a');
                if (a && !a.querySelector('video') && (a.innerText || '').trim().length < 20) {
                    a.style.setProperty('display', 'none', 'important');
                }

                const cell = (a || el).parentElement;
                if (cell && (cell.tagName === 'DIV' || cell.tagName === 'LI')) {
                    const txt = (cell.innerText || '').trim();
                    if (txt.length < 20 && !cell.querySelector('video') && !cell.querySelector('iframe') && !cell.querySelector('input')) {
                        cell.style.setProperty('display', 'none', 'important');
                        if (cell.parentElement) {
                            cell.parentElement.dataset.hadBanner = '1';
                        }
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

                // 2. 시청 페이지(플레이어 ~ 전체회차 사이)의 배너 영역 감지
                const hasPlayer = document.querySelector('iframe[src*="bunny"], iframe[src*="player"], video') !== null;
                let episodeHeaderTop = 99999;
                if (hasPlayer) {
                    document.querySelectorAll('h1, h2, h3, h4, div, span, p').forEach(el => {
                        const t = (el.innerText || '').trim();
                        if (t === '전체회차' || t.startsWith('전체회차')) {
                            const top = el.getBoundingClientRect().top + window.scrollY;
                            if (top > 100 && top < episodeHeaderTop) {
                                episodeHeaderTop = top;
                            }
                        }
                    });
                }

                // 3. 모든 배너 이미지 감지 (가로형 비율 >= 1.92, GIF, 외부 링크, 시청 페이지 플레이어 하단 배너)
                document.querySelectorAll('img').forEach(img => {
                    if (img.closest('video') || img.dataset.bannerChecked === '1') return;
                    const src = (img.src || '').toLowerCase();
                    const alt = (img.alt || '').toLowerCase();
                    const a = img.closest('a');
                    const href = a ? (a.href || '').toLowerCase() : '';
                    const onclick = a ? (a.getAttribute('onclick') || '').toLowerCase() : '';

                    const isGif = src.includes('.gif');
                    const isAdKeyword = /(banner|sponsor|casino|bet|slot|promo|partner|\/ad\/|_ad|ad_|\/go\/)/.test(src + ' ' + alt + ' ' + href + ' ' + onclick);
                    const isExternalOrPopup = a && (
                        a.target === '_blank' ||
                        onclick.includes('open') ||
                        onclick.includes('http') ||
                        (href.startsWith('http') && !href.includes('tvmon') && !href.includes('tmdb'))
                    );

                    // 시청 페이지에서 '전체회차' 목록보다 위쪽에 있는 120px 이상 이미지는 모두 배너 광고
                    const imgTop = img.getBoundingClientRect().top + window.scrollY;
                    const isWatchPageMidBanner = hasPlayer && imgTop > 0 && imgTop < episodeHeaderTop && (img.offsetWidth > 120 || img.naturalWidth > 120);

                    if (isGif || isAdKeyword || isExternalOrPopup || isWatchPageMidBanner) {
                        img.dataset.bannerChecked = '1';
                        hideBannerAndCell(img);
                        return;
                    }

                    if (img.complete && img.naturalWidth > 120 && img.naturalHeight > 20) {
                        img.dataset.bannerChecked = '1';
                        if (img.naturalWidth / img.naturalHeight >= 1.92) {
                            hideBannerAndCell(img);
                        }
                    } else if (!img.complete) {
                        img.addEventListener('load', function() {
                            img.dataset.bannerChecked = '1';
                            if (img.naturalWidth > 120 && img.naturalHeight > 20 && (img.naturalWidth / img.naturalHeight >= 1.92)) {
                                hideBannerAndCell(img);
                            }
                        }, { once: true });
                    }
                });

                // 4. CSS background-image로 된 배너 박스 숨김
                document.querySelectorAll('a[style*="background"], div[style*="background"]').forEach(el => {
                    if (el.dataset.bgChecked === '1' || el.querySelector('video') || el.querySelector('iframe')) return;
                    const bg = (el.style.backgroundImage || '').toLowerCase();
                    if (bg.includes('url(') && (el.innerText || '').trim().length < 15) {
                        const rect = el.getBoundingClientRect();
                        if (rect.width > 150 && rect.height > 30 && rect.height < 220) {
                            el.dataset.bgChecked = '1';
                            hideBannerAndCell(el);
                        }
                    }
                });

                // 5. 배너가 들어있던 그리드 박스 빈 공간 접기
                document.querySelectorAll('[data-had-banner="1"]').forEach(box => {
                    if (box.querySelector('video') || box.querySelector('iframe') || box.querySelector('input')) return;
                    const visibleChildren = Array.from(box.children).filter(c => c.style.display !== 'none' && c.offsetHeight > 10);
                    if (visibleChildren.length === 0) {
                        box.style.setProperty('display', 'none', 'important');
                    }
                });

                // 6. 지연 로딩(Lazy-load) 썸네일 즉시 활성화
                document.querySelectorAll('img[data-src], img[data-original], img[data-lazy]').forEach(img => {
                    const realSrc = img.getAttribute('data-src') || img.getAttribute('data-original') || img.getAttribute('data-lazy');
                    if (realSrc && (!img.src || img.src.startsWith('data:') || img.src.includes('loading'))) {
                        img.src = realSrc;
                    }
                });

                // 7. 하단 고정 탭에서 '영화, 드라마, 애니, 예능, 뉴토끼' 숨기고 '검색'만 유지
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
                    }, 150);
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

        initBrowserGradeDoHClient()
        setupWebView()
        setupButtons()
        setupBackNavigation()

        loadUrlWithoutFlash(baseUrl)
    }

    // 안드로이드 기본 BoringSSL(Conscrypt)과 크롬 TLS 1.3/1.2 암호화 순서를 유지한 DoH 클라이언트
    private fun initBrowserGradeDoHClient() {
        val chromeTlsSpec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
            .cipherSuites(
                CipherSuite.TLS_AES_128_GCM_SHA256,
                CipherSuite.TLS_AES_256_GCM_SHA384,
                CipherSuite.TLS_CHACHA20_POLY1305_SHA256,
                CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
                CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
                CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
                CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
                CipherSuite.TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256,
                CipherSuite.TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256
            )
            .build()

        val bootstrapClient = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectionSpecs(listOf(chromeTlsSpec, ConnectionSpec.CLEARTEXT))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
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

    private fun loadUrlWithoutFlash(url: String) {
        webView.alpha = 0f
        webView.loadUrl(url, mapOf("Referer" to baseUrl))
        webView.postDelayed({
            if (webView.alpha < 1f) {
                webView.evaluateJavascript(instantCleanJs, null)
                webView.alpha = 1f
            }
        }, 650)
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

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, instantCleanJs, setOf("*"))
        }

        cleanUa = WebSettings.getDefaultUserAgent(this)
            .replace("; wv", "")
            .replace(Regex("Version/\\d+\\.\\d+\\s+"), "")

        val chromeMatch = Regex("Chrome/(\\d+)").find(cleanUa)
        if (chromeMatch != null) {
            chromeMajorVersion = chromeMatch.groupValues[1]
        }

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

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                val scheme = uri.scheme?.lowercase() ?: return null
                if (scheme != "http" && scheme != "https") return null

                val host = uri.host ?: return null
                if (isBlockedDomain(host)) {
                    return WebResourceResponse("text/plain", "utf-8", 200, "OK", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }

                // tvmon1.com 자체는 네이티브 Chromium 엔진으로 직접 처리 (속도/세션 최적화)
                // 외부 스트리밍 플레이어(bunny-video 등) 및 외부 썸네일 CDN만 DoH + 크롬 브라우저 헤더로 처리
                if (host.contains("tvmon") && !useDoHForMainSite) {
                    return null
                }

                if (!request.method.equals("GET", ignoreCase = true)) {
                    return null
                }

                val urlStr = uri.toString()
                return try {
                    val reqBuilder = Request.Builder().url(urlStr).get()
                    var existingReferer: String? = null
                    var existingAccept: String? = null

                    request.requestHeaders?.forEach { (key, value) ->
                        val lowerKey = key.lowercase()
                        if (lowerKey == "referer") existingReferer = value
                        if (lowerKey == "accept") existingAccept = value
                        if (lowerKey != "accept-encoding" &&
                            lowerKey != "host" &&
                            lowerKey != "connection" &&
                            lowerKey != "content-length" &&
                            lowerKey != "x-requested-with" &&
                            lowerKey != "user-agent" &&
                            lowerKey != "referer") {
                            reqBuilder.header(key, value)
                        }
                    }

                    val isEmbedDoc = urlStr.contains("/v/") || urlStr.contains("/embed/") ||
                            (existingAccept?.contains("text/html") == true)

                    // Cloudflare WAF 통과를 위한 크롬 브라우저 표준 보안 헤더 부착
                    reqBuilder.header("User-Agent", cleanUa)
                    reqBuilder.header("Accept-Language", "ko-KR,ko;q=0.9,en-US;q=0.8,en;q=0.7")
                    reqBuilder.header("Sec-CH-UA", "\"Chromium\";v=\"$chromeMajorVersion\", \"Google Chrome\";v=\"$chromeMajorVersion\", \"Not_A Brand\";v=\"24\"")
                    reqBuilder.header("Sec-CH-UA-Mobile", "?1")
                    reqBuilder.header("Sec-CH-UA-Platform", "\"Android\"")

                    if (isEmbedDoc) {
                        reqBuilder.header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8")
                        reqBuilder.header("Sec-Fetch-Dest", "iframe")
                        reqBuilder.header("Sec-Fetch-Mode", "navigate")
                        reqBuilder.header("Sec-Fetch-Site", "cross-site")
                        reqBuilder.header("Upgrade-Insecure-Requests", "1")
                        reqBuilder.header("Referer", baseUrl)
                    } else {
                        reqBuilder.header("Accept", existingAccept ?: "*/*")
                        reqBuilder.header("Sec-Fetch-Dest", "empty")
                        reqBuilder.header("Sec-Fetch-Mode", "cors")
                        reqBuilder.header("Sec-Fetch-Site", "same-origin")
                        reqBuilder.header("Referer", existingReferer ?: "https://$host/")
                    }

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
                    val isTextType = mimeType.startsWith("text/") ||
                            mimeType.contains("javascript") ||
                            mimeType.contains("json") ||
                            mimeType.contains("xml") ||
                            mimeType.contains("mpegurl")
                    val encoding = mediaType?.charset()?.name() ?: if (isTextType) "UTF-8" else null

                    val respHeaders = mutableMapOf<String, String>()
                    for (i in 0 until response.headers.size) {
                        val name = response.headers.name(i)
                        val lowerName = name.lowercase()
                        if (lowerName != "content-encoding" &&
                            lowerName != "content-length" &&
                            lowerName != "transfer-encoding" &&
                            lowerName != "x-frame-options" &&
                            lowerName != "content-security-policy") {
                            respHeaders[name] = response.headers.value(i)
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
                view?.alpha = 0f
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                view?.evaluateJavascript(instantCleanJs, null)
                view?.postDelayed({
                    view.evaluateJavascript(instantCleanJs, null)
                    view.alpha = 1f
                }, 150)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
                view?.evaluateJavascript(instantCleanJs, null)
                view?.alpha = 1f

                val catName = pendingCategoryName
                val catKeys = pendingCategoryKeywords
                if (catName != null && catKeys != null) {
                    pendingCategoryName = null
                    pendingCategoryKeywords = null
                    navigateToCategory(catName, catKeys)
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                val host = request?.url?.host ?: ""
                if (request?.isForMainFrame == true && host.contains("tvmon") && !useDoHForMainSite) {
                    useDoHForMainSite = true
                    view?.reload()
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
            if (targetUrl.startsWith("http")) {
                loadUrlWithoutFlash(targetUrl)
            } else {
                pendingCategoryName = categoryName
                pendingCategoryKeywords = fallbackKeywords
                loadUrlWithoutFlash(baseUrl)
            }
        }
    }

    private fun setupButtons() {
        btnHome.setOnClickListener {
            pendingCategoryName = null
            pendingCategoryKeywords = null
            highlightTab(btnHome)
            loadUrlWithoutFlash(baseUrl)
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
