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
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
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

    private var pendingCategoryName: String? = null
    private var pendingCategoryKeywords: List<String>? = null

    // 로컬 DoH TCP 터널 서버 변수
    private var localProxyServer: ServerSocket? = null
    private var localProxyPort: Int = 0
    @Volatile
    private var isProxyRunning = false
    private val proxyExecutor = Executors.newCachedThreadPool()
    private lateinit var dohDns: DnsOverHttps
    private val dnsCache = ConcurrentHashMap<String, List<InetAddress>>()

    private val blockedHosts = hashSetOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adnxs.com", "popads.net", "popcash.net", "exoclick.com",
        "juicyads.com", "trafficjunky.com", "propellerads.com",
        "mgid.com", "taboola.com", "outbrain.com", "adsterra.com",
        "clickadu.com", "hilltopads.net", "ero-advertising.com",
        "mc.yandex.ru", "criteo.com"
    )

    // 상단 헤더 숨김 + 모든 배너 광고 제거 + 회차 썸네일 지연 로딩 강제 활성화 + 하단 바(검색만 유지)
    private val instantCleanJs = """
        (function() {
            window.open = function() { return null; };

            const css = `
                header, nav, .header, #header, .navbar, .top-bar, .gnb,
                iframe[src*="doubleclick"], iframe[src*="googlesyndication"],
                .banner, #banner, .ad-banner, .top-banner, .bottom-banner, .mid-banner,
                .popup, #popup, .layer-popup, .sponsor, #sponsor,
                a[rel*="nofollow"], a[rel*="sponsored"] {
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

                // 1. 지연 로딩(Lazy-load) 썸네일 속성을 실제 src로 즉시 전환 (전체회차 썸네일 로딩 해결)
                const lazyAttrs = ['data-src', 'data-original', 'data-lazy', 'data-echo', 'data-url', 'data-img', 'data-thumb'];
                document.querySelectorAll('img').forEach(img => {
                    for (const attr of lazyAttrs) {
                        const val = img.getAttribute(attr);
                        if (val && val.length > 4 && !val.startsWith('data:')) {
                            img.src = val;
                            img.removeAttribute(attr);
                            break;
                        }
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

                // 3. 시청 페이지(플레이어 ~ 전체회차 사이)의 배너 영역 감지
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

                // 4. 배너 광고 이미지 감지 (지연 로딩 썸네일은 제외하고 실제 배너만 제거)
                document.querySelectorAll('img').forEach(img => {
                    if (img.closest('video') || img.dataset.bannerChecked === '1') return;
                    const src = (img.src || '').toLowerCase();
                    const alt = (img.alt || '').toLowerCase();
                    const a = img.closest('a');
                    const href = a ? (a.href || '').toLowerCase() : '';
                    const onclick = a ? (a.getAttribute('onclick') || '').toLowerCase() : '';

                    // 회차/포스터 내부 링크는 배너 검사 제외
                    const isContentLink = href.includes('/watch') || href.includes('/view') || href.includes('/board') || href.includes('/movie') || href.includes('/drama') || href.includes('/ani');
                    if (isContentLink) {
                        img.dataset.bannerChecked = '1';
                        return;
                    }

                    const isAdKeyword = /(banner|sponsor|casino|bet|slot|promo|partner|\/ad\/|_ad|ad_|\/go\/)/.test(src + ' ' + alt + ' ' + href + ' ' + onclick);
                    const isExternalOrPopup = a && (
                        a.target === '_blank' ||
                        onclick.includes('open') ||
                        onclick.includes('http') ||
                        (href.startsWith('http') && !href.includes('tvmon') && !href.includes('tmdb'))
                    );

                    const imgTop = img.getBoundingClientRect().top + window.scrollY;
                    const isWatchPageMidBanner = hasPlayer && imgTop > 0 && imgTop < episodeHeaderTop && (img.offsetWidth > 120 || img.naturalWidth > 120);

                    if (isAdKeyword || isExternalOrPopup || isWatchPageMidBanner) {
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

                // 5. CSS background-image로 된 배너 박스 숨김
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

                // 6. 배너가 들어있던 그리드 박스 빈 공간 접기
                document.querySelectorAll('[data-had-banner="1"]').forEach(box => {
                    if (box.querySelector('video') || box.querySelector('iframe') || box.querySelector('input')) return;
                    const visibleChildren = Array.from(box.children).filter(c => c.style.display !== 'none' && c.offsetHeight > 10);
                    if (visibleChildren.length === 0) {
                        box.style.setProperty('display', 'none', 'important');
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

        initDoHResolver()
        startLocalConnectTunnel()
        setupWebView()
        setupButtons()
        setupBackNavigation()

        // WebView에 로컬 DoH TCP 터널 적용 후 첫 페이지 로드
        if (localProxyPort > 0 && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            val proxyConfig = ProxyConfig.Builder()
                .addProxyRule("127.0.0.1:$localProxyPort")
                .addDirect()
                .build()
            ProxyController.getInstance().setProxyOverride(
                proxyConfig,
                { command -> command.run() },
                { loadUrlWithoutFlash(baseUrl) }
            )
        } else {
            loadUrlWithoutFlash(baseUrl)
        }
    }

    private fun initDoHResolver() {
        val bootstrapClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()

        dohDns = DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("1.1.1.1"),
                InetAddress.getByName("1.0.0.1"),
                InetAddress.getByName("8.8.8.8"),
                InetAddress.getByName("8.8.4.4")
            )
            .build()
    }

    private fun resolveHostWithDoH(host: String): List<InetAddress> {
        dnsCache[host]?.let { return it }
        val resolved = try {
            dohDns.lookup(host)
        } catch (e: Exception) {
            InetAddress.getAllByName(host).toList()
        }
        if (resolved.isNotEmpty()) {
            dnsCache[host] = resolved
        }
        return resolved
    }

    // 진짜 Chromium 엔진이 직접 TLS/HTTP2 핸드셰이크를 수행하도록 Raw TCP 바이트만 중계하는 로컬 터널
    private fun startLocalConnectTunnel() {
        try {
            val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            localProxyServer = server
            localProxyPort = server.localPort
            isProxyRunning = true

            proxyExecutor.execute {
                while (isProxyRunning) {
                    try {
                        val client = server.accept()
                        proxyExecutor.execute { handleTunnelClient(client) }
                    } catch (e: Exception) {
                        if (!isProxyRunning) break
                    }
                }
            }
        } catch (e: Exception) {
            localProxyPort = 0
        }
    }

    // BufferedReader를 쓰지 않고 바이트 단위로 \r\n을 읽어 이후 TLS ClientHello 바이트 손실 방지
    private fun readLineBytes(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val curr = input.read()
            if (curr == -1) {
                return if (baos.size() == 0) null else baos.toString("UTF-8")
            }
            if (prev == '\r'.code && curr == '\n'.code) {
                val bytes = baos.toByteArray()
                return String(bytes, 0, bytes.size - 1, Charsets.UTF_8)
            }
            baos.write(curr)
            prev = curr
        }
    }

    private fun handleTunnelClient(client: Socket) {
        try {
            client.soTimeout = 30000
            client.tcpNoDelay = true
            val clientIn = client.getInputStream()
            val clientOut = client.getOutputStream()

            val requestLine = readLineBytes(clientIn) ?: run {
                client.close()
                return
            }

            val parts = requestLine.split(" ")
            if (parts.size < 3) {
                client.close()
                return
            }

            val method = parts[0].uppercase()
            val target = parts[1]

            if (method == "CONNECT") {
                // 나머지 프록시 헤더 소비
                while (true) {
                    val line = readLineBytes(clientIn) ?: break
                    if (line.isEmpty()) break
                }

                val hostPort = target.split(":")
                val host = hostPort[0]
                val port = hostPort.getOrNull(1)?.toIntOrNull() ?: 443

                if (isBlockedDomain(host)) {
                    clientOut.write("HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n".toByteArray())
                    clientOut.flush()
                    client.close()
                    return
                }

                val addresses = resolveHostWithDoH(host)
                val remote = Socket()
                remote.tcpNoDelay = true
                remote.connect(InetSocketAddress(addresses[0], port), 12000)

                clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                clientOut.flush()

                bridgeStreams(client, remote)
            } else {
                // 일반 HTTP 요청 처리
                val headerLines = mutableListOf<String>()
                var hostHeader = ""
                while (true) {
                    val line = readLineBytes(clientIn) ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Host:", ignoreCase = true)) {
                        hostHeader = line.substringAfter(":").trim()
                    }
                    if (!line.startsWith("Proxy-", ignoreCase = true)) {
                        headerLines.add(line)
                    }
                }

                val cleanHost = hostHeader.substringBefore(":")
                val port = if (hostHeader.contains(":")) hostHeader.substringAfter(":").toIntOrNull() ?: 80 else 80

                if (cleanHost.isEmpty() || isBlockedDomain(cleanHost)) {
                    client.close()
                    return
                }

                val path = if (target.startsWith("http://")) {
                    val withoutScheme = target.removePrefix("http://")
                    val slashIdx = withoutScheme.indexOf('/')
                    if (slashIdx >= 0) withoutScheme.substring(slashIdx) else "/"
                } else {
                    target
                }

                val addresses = resolveHostWithDoH(cleanHost)
                val remote = Socket()
                remote.tcpNoDelay = true
                remote.connect(InetSocketAddress(addresses[0], port), 12000)

                val remoteOut = remote.getOutputStream()
                val rebuilt = StringBuilder("$method $path ${parts[2]}\r\n")
                for (h in headerLines) {
                    rebuilt.append(h).append("\r\n")
                }
                rebuilt.append("\r\n")
                remoteOut.write(rebuilt.toString().toByteArray(Charsets.UTF_8))
                remoteOut.flush()

                bridgeStreams(client, remote)
            }
        } catch (e: Exception) {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun bridgeStreams(client: Socket, remote: Socket) {
        val cIn = client.getInputStream()
        val cOut = client.getOutputStream()
        val rIn = remote.getInputStream()
        val rOut = remote.getOutputStream()

        val upTask = proxyExecutor.submit {
            pipeBytes(cIn, rOut)
            try { remote.shutdownOutput() } catch (_: Exception) {}
        }
        pipeBytes(rIn, cOut)
        try { client.shutdownOutput() } catch (_: Exception) {}
        try { upTask.get(2, TimeUnit.SECONDS) } catch (_: Exception) {}
        try { remote.close() } catch (_: Exception) {}
        try { client.close() } catch (_: Exception) {}
    }

    private fun pipeBytes(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(16384)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (_: Exception) {
        }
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

    override fun onDestroy() {
        isProxyRunning = false
        try { localProxyServer?.close() } catch (_: Exception) {}
        proxyExecutor.shutdownNow()
        super.onDestroy()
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
