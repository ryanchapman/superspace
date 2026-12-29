package sh.superspace.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.CancellationSignal
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher

/** The Superspace page, from the host on this phone or on the user's own Mac, with what a page can't do on GrapheneOS around it. */
class MainActivity : Activity(), PageBridge.Actions, StartView.Actions {
    private lateinit var prefs: Prefs
    private lateinit var web: WebView
    private lateinit var startView: StartView
    private lateinit var bridge: PageBridge

    /** The page is up and has the bridge. A failed load is not a page. */
    private var pageReady = false
    private var loadFailed = false

    /** The key of the phone's host whose page is open, if one is. */
    private var openPhoneKey: String? = null
    private val onPhoneHost = ::phoneHostChanged

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var microphoneRequest: PermissionRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val root = FrameLayout(this)
        root.setBackgroundColor(getColor(R.color.background))
        // Android draws apps behind the system bars. Keep the page clear of them and of the keyboard.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        web = WebView(this)
        startView = StartView(this, this)
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(startView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        setUpWebView()
        bridge = PageBridge(web, this)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            if (web.visibility == View.VISIBLE && web.canGoBack()) web.goBack() else moveTaskToBack(true)
        }
        PhoneHost.listen(onPhoneHost)
        if (!handle(intent)) showStart()
        AlertService.sync(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onDestroy() {
        PhoneHost.forget(onPhoneHost)
        bridge.disconnect()
        web.destroy()
        super.onDestroy()
    }

    // ---- Which host -----------------------------------------------------------------------

    private fun showStart() {
        val host = prefs.host
        when {
            host == null -> showScreen { showChoice() }
            host.isPhone -> {
                HostService.sync(this)
                phoneHostChanged(PhoneHost.state)
            }
            else -> open(HostAddress.Link(host, null))
        }
    }

    /** Covers the page with one of the app's own screens. */
    private fun showScreen(show: StartView.() -> Unit) {
        startView.show()
        startView.visibility = View.VISIBLE
        web.visibility = View.INVISIBLE
    }

    private fun phoneHostChanged(state: PhoneHost.State) {
        if (prefs.host?.isPhone != true) return
        if (state !is PhoneHost.State.Ready) {
            // Once the host is gone another app could take its port, so nothing may stay connected to it.
            openPhoneKey = null
            web.loadUrl("about:blank")
            showScreen { showPhone(state) }
            return
        }
        if (openPhoneKey == state.pairingKey) return
        openPhoneKey = state.pairingKey
        CookieManager.getInstance().setCookie(
            HostAddress.PHONE.origin, readCookie(state.pairingKey) + "; Path=/; HttpOnly; SameSite=Strict",
        ) {
            if (openPhoneKey == state.pairingKey) web.loadUrl("${HostAddress.PHONE.origin}/#pair=${state.pairingKey}")
        }
        if (!prefs.accountsShown) startActivity(Intent(this, AccountsActivity::class.java))
    }

    /** True if the intent decided what to show. */
    private fun handle(intent: Intent): Boolean {
        if (intent.action == ACTION_CHANGE_HOST) {
            askToForget()
            return false
        }
        if (intent.action != Intent.ACTION_VIEW) return false
        val link = HostAddress.parse(intent.dataString ?: return false) ?: return false
        if (link.host == prefs.host) open(link) else confirmNewHost(link)
        return true
    }

    /** Any app or web page can send a link here, so a new address is used only after the user agrees. */
    private fun confirmNewHost(link: HostAddress.Link) {
        AlertDialog.Builder(this)
            .setTitle("Connect to this Mac?")
            .setMessage(
                link.host.origin.substringAfter("://") +
                    if (prefs.host?.isPhone == true) "\n\nAgents running on this phone stop. Their sessions and files stay." else "",
            )
            .setPositiveButton("Connect") { _, _ -> use(link.host); open(link) }
            .setNegativeButton("Cancel") { _, _ -> showStart() }
            .setOnCancelListener { showStart() }
            .show()
    }

    override fun runHere() {
        use(HostAddress.PHONE)
        showStart()
    }

    override fun connect(address: String) {
        val link = HostAddress.parse(address)
        if (link == null) {
            startView.showPairing("That isn’t a Tailscale address. It ends in .ts.net; the pairing code on your Mac contains it.", address)
        } else {
            use(link.host)
            open(link)
        }
    }

    override fun retry() = showStart()

    override fun chooseAgain() = startView.showChoice()

    override fun scan() = startActivityForResult(Intent(this, ScannerActivity::class.java), SCAN)

    /** Changes where the agents run; null to choose again. */
    private fun use(host: HostAddress?) {
        if (prefs.host == host) return
        forgetPageData()
        openPhoneKey = null
        prefs.host = host
        HostService.sync(this)
        AlertService.sync(this)
    }

    private fun open(link: HostAddress.Link) {
        web.loadUrl(link.url)
    }

    private fun askToForget() {
        val host = prefs.host ?: return
        AlertDialog.Builder(this)
            .setTitle("Choose where agents run?")
            .setMessage(
                if (host.isPhone) "Agents running on this phone stop. Their sessions and files stay."
                else "This phone forgets its pairing with the Mac. Nothing changes on the Mac.",
            )
            .setPositiveButton("Choose") { _, _ ->
                use(null)
                web.loadUrl("about:blank")
                showStart()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The pairing key and the unsent messages live in the page's storage. */
    private fun forgetPageData() {
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies(null)
        web.clearCache(true)
        web.clearHistory()
    }

    // ---- The page -------------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWebView() {
        web.setBackgroundColor(getColor(R.color.background))
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            val version = packageManager.getPackageInfo(packageName, 0).versionName
            userAgentString = "$userAgentString SuperspaceAndroid/$version"
        }
        WebView.setWebContentsDebuggingEnabled(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        web.webViewClient = PageClient()
        web.webChromeClient = PageChrome()
    }

    private inner class PageClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame || prefs.host?.owns(request.url.toString()) == true) return false
            // Everything else belongs in the browser, away from the page's storage. Only on a tap:
            // a page must not be able to open other apps by itself.
            if (request.hasGesture() && request.url.scheme in setOf("https", "http", "mailto")) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: ActivityNotFoundException) {
                    // No app for it.
                }
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            pageReady = false
            loadFailed = false
            bridge.disconnect()
        }

        override fun onPageFinished(view: WebView, url: String?) {
            val host = prefs.host ?: return
            if (loadFailed || pageReady || !host.owns(url)) return
            pageReady = true
            bridge.connect(host)
            web.visibility = View.VISIBLE
            startView.visibility = View.GONE
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) failed()
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            if (!pageReady) failed()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            recreate()
            return true
        }

        private fun failed() {
            loadFailed = true
            val host = prefs.host ?: return
            if (host.isPhone) {
                openPhoneKey = null
                showScreen { showPhone(PhoneHost.State.Failed("The page didn’t load.")) }
            } else {
                showScreen { showUnreachable(host) }
            }
        }
    }

    private inner class PageChrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            val microphoneOnly = request.resources.contentEquals(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            if (!microphoneOnly || prefs.host?.owns(request.origin.toString()) != true) return request.deny()
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                return request.grant(request.resources)
            }
            microphoneRequest?.deny()
            microphoneRequest = request
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE)
        }

        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            if (microphoneRequest == request) microphoneRequest = null
        }

        override fun onShowFileChooser(
            view: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = callback
            val pick = params.createIntent()
            if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            try {
                startActivityForResult(pick, FILES)
            } catch (_: ActivityNotFoundException) {
                fileCallback = null
                return false
            }
            return true
        }
    }

    // ---- What the page asks the app for ------------------------------------------------------

    override fun confirm(done: (error: String?) -> Unit) {
        val either = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        BiometricPrompt.Builder(this)
            .setTitle("Allow this action?")
            .setSubtitle("The agent goes ahead once you confirm")
            .setAllowedAuthenticators(either)
            .build()
            .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done(null)

                override fun onAuthenticationError(code: Int, message: CharSequence) = done(
                    if (code == BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL) {
                        "Not allowed. Set a screen lock on this phone to approve risky actions."
                    } else {
                        "Not allowed: it wasn’t confirmed on this phone."
                    },
                )
            })
    }

    override fun alertsOn() = prefs.alertsOn

    override fun signIn(agent: Agent) =
        startActivity(Intent(this, AccountsActivity::class.java).putExtra(AccountsActivity.AGENT, agent.name))

    override fun testAlert() = AlertService.test(this)

    @SuppressLint("BatteryLife")
    override fun setAlerts(on: Boolean, done: (error: String?) -> Unit) {
        if (!on) {
            prefs.alertsOn = false
            AlertService.sync(this)
            return done(null)
        }
        val notifications = getSystemService(NotificationManager::class.java)
        // For an app with this target version, Android itself asks when the first channel appears.
        AlertService.createChannels(notifications)
        if (!notifications.areNotificationsEnabled()) {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            return done("Allow notifications for Superspace, then turn alerts on again.")
        }
        prefs.alertsOn = true
        AlertService.sync(this)
        // Without this, Android cuts the connection whenever the phone lies still for a while.
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", packageName, null)),
            )
        }
        done(null)
    }

    // ---- Answers from other screens ------------------------------------------------------------

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        val granted = results.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (code) {
            MICROPHONE -> {
                microphoneRequest?.let { if (granted) it.grant(it.resources) else it.deny() }
                microphoneRequest = null
            }
        }
    }

    @Deprecated("The replacement needs AndroidX")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        when (code) {
            FILES -> {
                val clip = data?.clipData
                val files = when {
                    result != RESULT_OK -> null
                    clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
                    else -> WebChromeClient.FileChooserParams.parseResult(result, data)
                }
                fileCallback?.onReceiveValue(files)
                fileCallback = null
            }
            SCAN -> if (result == RESULT_OK) connect(data?.getStringExtra(ScannerActivity.TEXT).orEmpty())
        }
    }

    private companion object {
        const val ACTION_CHANGE_HOST = "sh.superspace.android.CHANGE_HOST"
        const val SCAN = 1
        const val FILES = 2
        const val MICROPHONE = 3
    }
}
