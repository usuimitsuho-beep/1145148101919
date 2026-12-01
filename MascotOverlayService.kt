package com.commander.aimascot

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs

class MascotOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var rootView: View

    private lateinit var webView: WebView
    private lateinit var bubbleContainer: LinearLayout
    private lateinit var txtBubbleHeader: TextView
    private lateinit var txtBubbleMessage: TextView
    private lateinit var actionBar: LinearLayout
    private lateinit var chatInputBar: LinearLayout
    private lateinit var editChatInput: EditText

    private lateinit var config: AppConfig
    private lateinit var modelManager: ModelStorageManager
    private lateinit var aiRouter: AiRouter

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var engineReady = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> evalJs("window.MascotAPI && window.MascotAPI.setPaused(true);")
                Intent.ACTION_SCREEN_ON -> evalJs("window.MascotAPI && window.MascotAPI.setPaused(false);")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        isRunning = true
        activeInstance = this

        config = AppConfig(this)
        modelManager = ModelStorageManager(this)
        aiRouter = AiRouter(config)

        startForegroundNotification()
        registerScreenReceiver()
        setupOverlayWindow()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_RELOAD_ALL) {
            applyCurrentSettingsToWebView(reloadModel = true)
        } else if (intent?.action == ACTION_UPDATE_CALIBRATION) {
            applyCurrentSettingsToWebView(reloadModel = false)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        if (activeInstance === this) activeInstance = null
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        serviceScope.cancel()
        try {
            webView.destroy()
            windowManager.removeView(rootView)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val channelId = "ai_mascot_overlay_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                channelId,
                "AI 3Dマスコット常駐",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("AI 3Dマスコット待機中")
            .setContentText("画面端のマスコットをタップするとアドバイス・会話ができます")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun registerScreenReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupOverlayWindow() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        rootView = LayoutInflater.from(this).inflate(R.layout.overlay_mascot, null)

        val dm = resources.displayMetrics
        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels * 0.56f).toInt()
            y = (dm.heightPixels * 0.45f).toInt()
        }

        webView = rootView.findViewById(R.id.mascotWebView)
        bubbleContainer = rootView.findViewById(R.id.bubbleContainer)
        txtBubbleHeader = rootView.findViewById(R.id.txtBubbleHeader)
        txtBubbleMessage = rootView.findViewById(R.id.txtBubbleMessage)
        actionBar = rootView.findViewById(R.id.actionBar)
        chatInputBar = rootView.findViewById(R.id.chatInputBar)
        editChatInput = rootView.findViewById(R.id.editChatInput)

        setupWebView()
        setupControls()
        setupTouchDragAndTap(rootView.findViewById(R.id.touchInterceptor))

        windowManager.addView(rootView, layoutParams)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.setBackgroundColor(Color.TRANSPARENT)
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mediaPlaybackRequiresUserGesture = false

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", ModelStorageManager.SafeAssetsPathHandler(this))
            .addPathHandler("/models/", ModelStorageManager.CaseInsensitiveDirPathHandler(modelManager.getModelsDir()))
            .build()

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                return assetLoader.shouldInterceptRequest(request.url)
            }
        }

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("https://appassets.androidplatform.net/assets/web/mascot.html")
    }

    private fun setupControls() {
        rootView.findViewById<View>(R.id.btnCloseBubble).setOnClickListener {
            bubbleContainer.visibility = View.GONE
        }

        rootView.findViewById<View>(R.id.btnScreenAdvice).setOnClickListener {
            actionBar.visibility = View.GONE
            setFocusableMode(false)
            triggerScreenAdvice()
        }

        rootView.findViewById<View>(R.id.btnOpenChat).setOnClickListener {
            actionBar.visibility = View.GONE
            chatInputBar.visibility = View.VISIBLE
            setFocusableMode(true)
            editChatInput.requestFocus()
            mainHandler.postDelayed({
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(editChatInput, InputMethodManager.SHOW_IMPLICIT)
            }, 120)
        }

        rootView.findViewById<View>(R.id.btnSendChat).setOnClickListener {
            submitChatMessage()
        }

        editChatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitChatMessage()
                true
            } else false
        }

        rootView.findViewById<View>(R.id.btnCloseChat).setOnClickListener {
            closeChatInput()
        }

        rootView.findViewById<View>(R.id.btnCycleMotion).setOnClickListener {
            cycleMotionStyle()
        }

        rootView.findViewById<View>(R.id.btnOpenSettings).setOnClickListener {
            actionBar.visibility = View.GONE
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        }

        rootView.findViewById<View>(R.id.btnHideOverlay).setOnClickListener {
            stopSelf()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchDragAndTap(touchView: View) {
        var initialX = 0
        var initialY = 0
        var downRawX = 0f
        var downRawY = 0f
        var isDragging = false
        val touchSlopPx = (12 * resources.displayMetrics.density).toInt()

        touchView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx) {
                        isDragging = true
                    }
                    if (isDragging) {
                        layoutParams.x = initialX + dx
                        layoutParams.y = initialY + dy
                        windowManager.updateViewLayout(rootView, layoutParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        onMascotTapped()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun onMascotTapped() {
        val show = actionBar.visibility != View.VISIBLE
        actionBar.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            evalJs("window.MascotAPI && window.MascotAPI.react('happy', 1.2, 'nod');")
        }
    }

    private fun closeChatInput() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(editChatInput.windowToken, 0)
        chatInputBar.visibility = View.GONE
        setFocusableMode(false)
    }

    private fun setFocusableMode(focusable: Boolean) {
        val flags = if (focusable) {
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        if (layoutParams.flags != flags) {
            layoutParams.flags = flags
            windowManager.updateViewLayout(rootView, layoutParams)
        }
    }

    private fun submitChatMessage() {
        val msg = editChatInput.text.toString().trim()
        if (msg.isEmpty()) return
        editChatInput.setText("")
        closeChatInput()

        val persona = config.getActivePersona()
        showBubble("${persona.name} (思考中...)", "考えています...")
        evalJs("window.MascotAPI && window.MascotAPI.react('thinking', 0, 'none');")

        serviceScope.launch {
            val reply = aiRouter.send(userText = msg, screenshotBase64 = null, isScreenAdvice = false)
            presentAiReply(persona, reply)
        }
    }

    private fun triggerScreenAdvice() {
        val acc = MascotAccessibilityService.instance
        val persona = config.getActivePersona()
        if (acc == null) {
            showBubble(
                persona.name,
                "画面読み取りがまだオフです。「設定」からユーザー補助の『AI 3Dマスコット 画面読み取り』をオンにしてくださいね。"
            )
            return
        }

        val prevBubble = bubbleContainer.visibility
        bubbleContainer.visibility = View.GONE

        mainHandler.postDelayed({
            acc.captureScreenBase64 { base64, err ->
                mainHandler.post {
                    if (err != null || base64 == null) {
                        if (prevBubble == View.VISIBLE) bubbleContainer.visibility = View.VISIBLE
                        showBubble(persona.name, err ?: "画面を読み取れませんでした。")
                        return@post
                    }

                    showBubble("${persona.name} (画面を確認中...)", "画面を見てアドバイスを考えています...")
                    evalJs("window.MascotAPI && window.MascotAPI.react('thinking', 0, 'nod');")

                    serviceScope.launch {
                        val prompt = "今スマホに表示されている画面を見て、状況に合わせた役立つアドバイスや気の利いた一言をお願いします。"
                        val reply = aiRouter.send(
                            userText = prompt,
                            screenshotBase64 = base64,
                            isScreenAdvice = true
                        )
                        presentAiReply(persona, reply)
                    }
                }
            }
        }, 160)
    }

    private fun presentAiReply(persona: Persona, reply: AiReply) {
        showBubble("${persona.name}・${reply.providerLabel}", reply.text)
        val speakSeconds = (reply.text.length * 0.085f).coerceIn(2.0f, 8.0f)
        val em = JSONObject.quote(reply.emotion)
        val ges = JSONObject.quote(reply.gesture)
        evalJs("window.MascotAPI && window.MascotAPI.react($em, $speakSeconds, $ges);")
    }

    private fun cycleMotionStyle() {
        val list = config.getPersonas()
        val active = config.getActivePersona()
        val keys = AppConfig.MOTION_STYLE_KEYS
        val nextIdx = (keys.indexOf(active.motionStyle) + 1) % keys.size
        val nextKey = keys[nextIdx]
        val updated = list.map { if (it.id == active.id) it.copy(motionStyle = nextKey) else it }
        config.savePersonas(updated)

        evalJs("window.MascotAPI && window.MascotAPI.setMotionStyle(${JSONObject.quote(nextKey)});")
        showBubble(active.name, "動きのタイプを「${AppConfig.motionLabel(nextKey)}」に切り替えました！")
    }

    private fun showBubble(header: String, message: String) {
        txtBubbleHeader.text = header
        txtBubbleMessage.text = message
        bubbleContainer.visibility = View.VISIBLE
    }

    fun applyCurrentSettingsToWebView(reloadModel: Boolean) {
        if (!engineReady) return
        val model = modelManager.getModelById(config.activeModelId)
        val cal = config.getCalibration(model.id)
        val persona = config.getActivePersona()

        evalJs("window.MascotAPI && window.MascotAPI.setMotionStyle(${JSONObject.quote(persona.motionStyle)});")
        evalJs(
            "window.MascotAPI && window.MascotAPI.setCalibration(${cal.armSpreadDeg}, ${cal.zoom}, ${cal.offsetY}, ${cal.motionScale});"
        )
        if (reloadModel) {
            evalJs("window.MascotAPI && window.MascotAPI.loadModel(${JSONObject.quote(model.url)}, ${JSONObject.quote(model.type)});")
        }
    }

    private fun evalJs(script: String) {
        mainHandler.post {
            try {
                webView.evaluateJavascript(script, null)
            } catch (_: Exception) {
            }
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun onEngineReady() {
            engineReady = true
            mainHandler.post {
                applyCurrentSettingsToWebView(reloadModel = true)
            }
        }

        @JavascriptInterface
        fun onModelLoaded(summary: String) {
            mainHandler.post {
                val persona = config.getActivePersona()
                showBubble(persona.name, "準備が整いました！タップして話しかけるか、画面アドバイスを試してみてください。\n($summary)")
                evalJs("window.MascotAPI && window.MascotAPI.react('happy', 2.4, 'wave');")
            }
        }
    }

    companion object {
        const val NOTIF_ID = 1001
        const val ACTION_RELOAD_ALL = "com.commander.aimascot.RELOAD_ALL"
        const val ACTION_UPDATE_CALIBRATION = "com.commander.aimascot.UPDATE_CAL"

        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var activeInstance: MascotOverlayService? = null
    }
}
