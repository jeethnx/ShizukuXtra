package moe.shizuku.manager.cloner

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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.app.ThemeHelper
import kotlin.math.abs

/**
 * Persistent XtraSpace floating edge handle & frosted-glass cat bubble:
 * - While using the phone normally (tapping outside the bubble), the frosted cat circle glides
 *   off-screen leaving ONLY a clean, bare arrow (no circle, no background, no border!).
 * - Tap or swipe the bare arrow inward -> the dead-center upright cat bubble (theme-colored eyes,
 *   equal 48dp icon sizing) glides smoothly out from that edge.
 * - Long-press & slide on the bare arrow -> reposition smoothly along Left, Right, or Bottom edge.
 * - Edge position (Left / Right / Bottom swipe-up) is configurable in Shizuku Settings.
 * - Tapping the bubble spins 360° and fans out equal-sized custom icons for all open tabs
 *   (opens downward from Left/Right, upward from Bottom).
 */
class XtraSpaceBubbleService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager

    // Bare white rounded floating arrow (NO circle, NO shape, NO background!)
    private var arrowView: RoundedArrowView? = null
    private var arrowParams: WindowManager.LayoutParams? = null

    // Revealed floating frosted-glass cat bubble + open-tab fan window
    private var bubbleRoot: LinearLayout? = null
    private var bubbleCircle: FrameLayout? = null
    private var bubbleIcon: ImageView? = null
    private var bubbleBellBadge: FrameLayout? = null
    private var fanContainer: LinearLayout? = null
    private var dismissZone: FrameLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var edge: AppSpaceEngine.BubbleEdge = AppSpaceEngine.BubbleEdge.RIGHT
    private var edgeFraction: Float = 0.34f
    private var isRevealed = false
    private var isExpanded = false
    private var touchSlop = 16
    private var uprightCatBitmap: Bitmap? = null
    private var themePrimaryColor: Int = Color.parseColor("#6B7AE8")

    private val autoTuckRunnable = Runnable {
        if (isRevealed) hideBubbleToArrow()
    }

    private val settingsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                AppSpaceEngine.ACTION_PENDING_NOTIF_CHANGED -> {
                    updateMainBellBadge()
                    if (isExpanded) rebuildFanItems()
                }
                AppSpaceEngine.ACTION_BUBBLE_SETTINGS_CHANGED -> {
                    edge = AppSpaceEngine.getBubbleEdge()
                    edgeFraction = AppSpaceEngine.getBubbleEdgeFraction()
                    hideBubbleToArrow(immediate = true)
                    positionArrowWindow()
                }
                AppSpaceEngine.ACTION_OPEN_SESSIONS_CHANGED -> {
                    if (AppSpaceEngine.getOpenSessions().isEmpty()) {
                        stopSelf()
                    } else if (isExpanded) {
                        rebuildFanItems()
                    }
                }
                Intent.ACTION_PACKAGE_REMOVED, Intent.ACTION_PACKAGE_FULLY_REMOVED -> {
                    scope.launch {
                        AppSpaceEngine.reconcileClonedPackages(applicationContext, AppSpaceEngine.getSavedSpaceUserId().takeIf { it > 0 })
                        if (AppSpaceEngine.getOpenSessions().isEmpty()) {
                            stopSelf()
                        } else if (isExpanded) {
                            rebuildFanItems()
                        }
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        edge = AppSpaceEngine.getBubbleEdge()
        edgeFraction = AppSpaceEngine.getBubbleEdgeFraction()
        ensureChannel()
        startAsForeground()
        if (AppSpaceEngine.getOpenSessions().isEmpty() || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        ContextCompat.registerReceiver(
            this,
            settingsReceiver,
            IntentFilter().apply {
                addAction(AppSpaceEngine.ACTION_PENDING_NOTIF_CHANGED)
                addAction(AppSpaceEngine.ACTION_BUBBLE_SETTINGS_CHANGED)
                addAction(AppSpaceEngine.ACTION_OPEN_SESSIONS_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this,
            packageRemovedReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
                addDataScheme("package")
            },
            ContextCompat.RECEIVER_EXPORTED
        )
        themePrimaryColor = resolveThemePrimaryColor()
        uprightCatBitmap = createCenteredUprightCatBitmap(themePrimaryColor)
        attachArrowAndBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || AppSpaceEngine.getOpenSessions().isEmpty()) {
            runCatching { startAsForeground() }
            stopSelf()
            return START_NOT_STICKY
        }
        val latestPrimary = resolveThemePrimaryColor()
        val themeChanged = latestPrimary != themePrimaryColor
        if (themeChanged) {
            themePrimaryColor = latestPrimary
            uprightCatBitmap = createCenteredUprightCatBitmap(themePrimaryColor)
            bubbleIcon?.setImageBitmap(uprightCatBitmap)
            arrowView?.invalidate()
        }
        val latestEdge = AppSpaceEngine.getBubbleEdge()
        if (latestEdge != edge) {
            edge = latestEdge
            edgeFraction = AppSpaceEngine.getBubbleEdgeFraction()
            hideBubbleToArrow(immediate = true)
            positionArrowWindow()
        }
        if (arrowView == null && Settings.canDrawOverlays(this)) {
            if (uprightCatBitmap == null) uprightCatBitmap = createCenteredUprightCatBitmap(themePrimaryColor)
            attachArrowAndBubble()
        } else {
            updateMainBellBadge()
            if (isExpanded || themeChanged) rebuildFanItems()
        }
        return START_STICKY
    }

    private val packageRemovedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            scope.launch {
                AppSpaceEngine.reconcileClonedPackages(applicationContext, AppSpaceEngine.getSavedSpaceUserId().takeIf { it > 0 })
                if (AppSpaceEngine.getOpenSessions().isEmpty()) {
                    stopSelf()
                } else if (isExpanded) {
                    rebuildFanItems()
                }
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(autoTuckRunnable)
        runCatching { unregisterReceiver(settingsReceiver) }
        runCatching { unregisterReceiver(packageRemovedReceiver) }
        detachViews()
        scope.cancel()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun resolveThemePrimaryColor(): Int {
        return runCatching {
            val baseCtx = android.view.ContextThemeWrapper(this, R.style.ThemeOverlay)
            val accentRes = ThemeHelper.getAccentStyleRes(this)
            val themedCtx = when {
                ThemeHelper.isUsingSystemColor() ->
                    DynamicColors.wrapContextIfAvailable(baseCtx)
                accentRes != 0 -> android.view.ContextThemeWrapper(baseCtx, accentRes)
                else -> baseCtx
            }
            MaterialColors.getColor(themedCtx, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#6B7AE8"))
        }.getOrDefault(Color.parseColor("#6B7AE8"))
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "XtraSpace Edge Arrow",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        setShowBadge(false)
                        description = "Keeps your floating XtraSpace edge arrow available across all apps"
                    }
                )
            }
        }
    }

    private fun startAsForeground() {
        val dismissIntent = Intent(this, XtraSpaceBubbleService::class.java).apply { action = ACTION_STOP }
        val dismissPi = PendingIntent.getService(
            this, 2001, dismissIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = Intent(this, AppSpaceActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openPi = PendingIntent.getActivity(
            this, 2002, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_app_space_24)
            .setContentTitle("XtraSpace Edge Arrow Active")
            .setContentText("Tap or swipe arrow · Hold to slide along edge")
            .setContentIntent(openPi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Dismiss", dismissPi)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun createCenteredUprightCatBitmap(eyeColor: Int): Bitmap? = runCatching {
        val raw = BitmapFactory.decodeResource(resources, R.drawable.ic_icon_fg_standard) ?: return null
        val tmpSize = raw.width
        val tmp = Bitmap.createBitmap(tmpSize, tmpSize, Bitmap.Config.ARGB_8888)
        val tmpCanvas = Canvas(tmp)
        val m = Matrix().apply {
            postRotate(-25.12f, tmpSize / 2f, tmpSize / 2f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        tmpCanvas.drawBitmap(raw, m, paint)

        val targetR = Color.red(eyeColor)
        val targetG = Color.green(eyeColor)
        val targetB = Color.blue(eyeColor)

        val pixels = IntArray(tmpSize * tmpSize)
        tmp.getPixels(pixels, 0, tmpSize, 0, 0, tmpSize, tmpSize)
        var minX = tmpSize
        var maxX = 0
        var minY = tmpSize
        var maxY = 0
        for (y in 0 until tmpSize) {
            val rowOff = y * tmpSize
            for (x in 0 until tmpSize) {
                val px = pixels[rowOff + x]
                val a = px ushr 24
                if (a > 100) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                if (a > 120) {
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    val eyeScore = ((b - r) - 20) / 85f
                    if (eyeScore > 0f) {
                        val t = eyeScore.coerceIn(0f, 1f)
                        val nr = (r + (targetR - r) * t).toInt().coerceIn(0, 255)
                        val ng = (g + (targetG - g) * t).toInt().coerceIn(0, 255)
                        val nb = (b + (targetB - b) * t).toInt().coerceIn(0, 255)
                        pixels[rowOff + x] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                    }
                }
            }
        }
        tmp.setPixels(pixels, 0, tmpSize, 0, 0, tmpSize, tmpSize)
        if (maxX <= minX || maxY <= minY) return raw

        val cropW = maxX - minX + 1
        val cropH = maxY - minY + 1
        val cropped = Bitmap.createBitmap(tmp, minX, minY, cropW, cropH)

        val outSize = 160
        val out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val targetMax = outSize * 0.88f
        val scale = targetMax / maxOf(cropW, cropH)
        val drawW = cropW * scale
        val drawH = cropH * scale
        val drawMatrix = Matrix().apply {
            postScale(scale, scale)
            postTranslate((outSize - drawW) / 2f, (outSize - drawH) / 2f)
        }
        canvas.drawBitmap(cropped, drawMatrix, paint)
        tmp.recycle()
        cropped.recycle()
        out
    }.getOrNull()

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachArrowAndBubble() {
        val circleSz = dp(CIRCLE_SIZE_DP)
        val iconSz = dp(ICON_ART_DP)

        // 1. Bare pure-white rounded arrow (NO circle, NO background, NO shape, NO border!)
        val arrow = RoundedArrowView(this).apply {
            edge = this@XtraSpaceBubbleService.edge
            contentDescription = "Reveal XtraSpace bubble"
        }
        val aLp = WindowManager.LayoutParams(
            dp(36),
            dp(48),
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )

        var downRawX = 0f
        var downRawY = 0f
        var startOffset = 0
        var isHoldSliding = false
        var revealedBySwipe = false
        val longPressRunnable = Runnable {
            isHoldSliding = true
            arrow.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            arrow.animate().scaleX(1.25f).scaleY(1.25f).setDuration(100L).start()
        }

        arrow.setOnTouchListener { v, ev ->
            val dm = resources.displayMetrics
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startOffset = if (edge == AppSpaceEngine.BubbleEdge.BOTTOM) aLp.x else aLp.y
                    isHoldSliding = false
                    revealedBySwipe = false
                    mainHandler.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (isHoldSliding) {
                        // Slide the bare arrow smoothly along the configured edge!
                        if (edge == AppSpaceEngine.BubbleEdge.BOTTOM) {
                            val maxX = (dm.widthPixels - dp(40)).coerceAtLeast(1)
                            aLp.x = (startOffset + dx).toInt().coerceIn(dp(12), maxX)
                            edgeFraction = (aLp.x.toFloat() / dm.widthPixels).coerceIn(0.08f, 0.90f)
                        } else {
                            val maxY = (dm.heightPixels - dp(120)).coerceAtLeast(1)
                            aLp.y = (startOffset + dy).toInt().coerceIn(dp(56), maxY)
                            edgeFraction = (aLp.y.toFloat() / dm.heightPixels).coerceIn(0.08f, 0.90f)
                        }
                        runCatching { wm.updateViewLayout(arrow, aLp) }
                    } else if (!revealedBySwipe) {
                        val swipedInward = when (edge) {
                            AppSpaceEngine.BubbleEdge.LEFT -> dx > dp(18)
                            AppSpaceEngine.BubbleEdge.RIGHT -> dx < -dp(18)
                            AppSpaceEngine.BubbleEdge.BOTTOM -> dy < -dp(18)
                        }
                        if (swipedInward) {
                            mainHandler.removeCallbacks(longPressRunnable)
                            revealedBySwipe = true
                            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            revealBubbleFromArrow()
                        } else if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            mainHandler.removeCallbacks(longPressRunnable)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isHoldSliding) {
                        isHoldSliding = false
                        arrow.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                        AppSpaceEngine.setBubbleEdgeFraction(edgeFraction)
                    } else if (!revealedBySwipe) {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        revealBubbleFromArrow()
                    }
                    true
                }
                else -> false
            }
        }

        // 2. Revealed frosted-glass upright cat circle + open-tab fan (starts hidden; auto-tucks on outside tap!)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            clipChildren = false
            clipToPadding = false
        }

        val circleWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(circleSz, circleSz)
            clipChildren = false
            clipToPadding = false
        }

        val circle = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(circleSz, circleSz)
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtils.setAlphaComponent(Color.parseColor("#2A314C"), 210))
                setStroke(dp(1), ColorUtils.setAlphaComponent(Color.WHITE, 150))
            }
        }
        val iv = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(uprightCatBitmap)
        }
        circle.addView(iv)

        val bellBadge = XtraSpaceNotificationListener.createRedBellBadgeView(this, sizeDp = 16).apply {
            visibility = View.GONE
        }
        circleWrap.addView(circle)
        circleWrap.addView(bellBadge)

        val fan = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            clipChildren = false
            clipToPadding = false
        }

        val bLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )

        // Tapping ANYWHERE else on the phone auto-tucks the bubble back to the bare edge arrow!
        root.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE && isRevealed) {
                hideBubbleToArrow()
                return@setOnTouchListener true
            }
            false
        }

        circle.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            scheduleAutoTuck(7000L)
            toggleFan()
        }
        circle.setOnLongClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            hideBubbleToArrow()
            true
        }

        // Bottom-center circular dismiss target shown if needed
        val dz = FrameLayout(this).apply { visibility = View.GONE }

        arrowView = arrow
        arrowParams = aLp
        bubbleRoot = root
        bubbleCircle = circle
        bubbleIcon = iv
        bubbleBellBadge = bellBadge
        fanContainer = fan
        dismissZone = dz
        bubbleParams = bLp

        runCatching {
            wm.addView(arrow, aLp)
            wm.addView(root, bLp)
        }.onFailure {
            stopSelf()
        }
        positionArrowWindow()
        updateMainBellBadge()
    }

    private fun arrowGlyphFor(e: AppSpaceEngine.BubbleEdge): String = when (e) {
        AppSpaceEngine.BubbleEdge.LEFT -> "›"
        AppSpaceEngine.BubbleEdge.RIGHT -> "‹"
        AppSpaceEngine.BubbleEdge.BOTTOM -> "⌃"
    }

    private fun positionArrowWindow() {
        val arrow = arrowView ?: return
        val aLp = arrowParams ?: return
        val dm = resources.displayMetrics
        arrow.edge = edge
        arrow.invalidate()

        when (edge) {
            AppSpaceEngine.BubbleEdge.LEFT -> {
                aLp.gravity = Gravity.TOP or Gravity.START
                aLp.x = 0
                aLp.y = (dm.heightPixels * edgeFraction).toInt().coerceIn(dp(56), (dm.heightPixels - dp(120)).coerceAtLeast(56))
            }
            AppSpaceEngine.BubbleEdge.RIGHT -> {
                aLp.gravity = Gravity.TOP or Gravity.START
                aLp.x = dm.widthPixels - dp(36)
                aLp.y = (dm.heightPixels * edgeFraction).toInt().coerceIn(dp(56), (dm.heightPixels - dp(120)).coerceAtLeast(56))
            }
            AppSpaceEngine.BubbleEdge.BOTTOM -> {
                aLp.gravity = Gravity.TOP or Gravity.START
                aLp.x = (dm.widthPixels * edgeFraction).toInt().coerceIn(dp(24), (dm.widthPixels - dp(60)).coerceAtLeast(24))
                aLp.y = dm.heightPixels - dp(54)
            }
        }
        runCatching { wm.updateViewLayout(arrow, aLp) }
    }

    private fun positionBubbleWindow() {
        val root = bubbleRoot ?: return
        val bLp = bubbleParams ?: return
        val fan = fanContainer ?: return
        val circleWrap = (bubbleCircle?.parent as? View) ?: return
        val dm = resources.displayMetrics
        val circleSz = dp(CIRCLE_SIZE_DP)

        root.removeAllViews()
        if (edge == AppSpaceEngine.BubbleEdge.BOTTOM) {
            // Fan opens UPWARD from the bottom edge!
            fan.setPadding(0, 0, 0, dp(8))
            root.addView(fan)
            root.addView(circleWrap)
            bLp.gravity = Gravity.BOTTOM or Gravity.START
            bLp.x = ((dm.widthPixels * edgeFraction) - circleSz / 2f).toInt()
                .coerceIn(dp(12), (dm.widthPixels - circleSz - dp(12)).coerceAtLeast(12))
            bLp.y = dp(24)
        } else {
            fan.setPadding(0, dp(8), 0, 0)
            root.addView(circleWrap)
            root.addView(fan)
            bLp.gravity = Gravity.TOP or Gravity.START
            bLp.x = if (edge == AppSpaceEngine.BubbleEdge.RIGHT) {
                dm.widthPixels - circleSz - dp(14)
            } else {
                dp(14)
            }
            bLp.y = (dm.heightPixels * edgeFraction).toInt()
                .coerceIn(dp(56), (dm.heightPixels - dp(160)).coerceAtLeast(56))
        }
        runCatching { wm.updateViewLayout(root, bLp) }
    }

    private fun revealBubbleFromArrow() {
        val arrow = arrowView ?: return
        val root = bubbleRoot ?: return
        if (isRevealed) return
        isRevealed = true

        positionBubbleWindow()
        arrow.animate().alpha(0f).setDuration(120L).withEndAction {
            arrow.visibility = View.GONE
            arrow.alpha = 1f
        }.start()

        val startTx = when (edge) {
            AppSpaceEngine.BubbleEdge.LEFT -> -dp(48).toFloat()
            AppSpaceEngine.BubbleEdge.RIGHT -> dp(48).toFloat()
            AppSpaceEngine.BubbleEdge.BOTTOM -> 0f
        }
        val startTy = if (edge == AppSpaceEngine.BubbleEdge.BOTTOM) dp(48).toFloat() else 0f

        root.visibility = View.VISIBLE
        root.alpha = 0f
        root.translationX = startTx
        root.translationY = startTy
        root.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        updateMainBellBadge()
        scheduleAutoTuck(5500L)
    }

    private fun hideBubbleToArrow(immediate: Boolean = false) {
        mainHandler.removeCallbacks(autoTuckRunnable)
        val arrow = arrowView ?: return
        val root = bubbleRoot ?: return
        isRevealed = false
        isExpanded = false
        fanContainer?.visibility = View.GONE

        if (immediate) {
            root.visibility = View.GONE
            arrow.visibility = View.VISIBLE
            arrow.alpha = 1f
            return
        }

        val endTx = when (edge) {
            AppSpaceEngine.BubbleEdge.LEFT -> -dp(48).toFloat()
            AppSpaceEngine.BubbleEdge.RIGHT -> dp(48).toFloat()
            AppSpaceEngine.BubbleEdge.BOTTOM -> 0f
        }
        val endTy = if (edge == AppSpaceEngine.BubbleEdge.BOTTOM) dp(48).toFloat() else 0f

        root.animate()
            .alpha(0f)
            .translationX(endTx)
            .translationY(endTy)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                root.visibility = View.GONE
                root.alpha = 1f
                root.translationX = 0f
                root.translationY = 0f
            }
            .start()

        arrow.visibility = View.VISIBLE
        arrow.alpha = 0f
        arrow.animate().alpha(1f).setDuration(180L).start()
    }

    private fun scheduleAutoTuck(delayMs: Long) {
        mainHandler.removeCallbacks(autoTuckRunnable)
        mainHandler.postDelayed(autoTuckRunnable, delayMs)
    }

    private fun updateMainBellBadge() {
        val badge = bubbleBellBadge ?: return
        badge.visibility = if (AppSpaceEngine.getPendingNotificationPackages().isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun toggleFan() {
        val iv = bubbleIcon ?: return
        iv.animate()
            .rotationBy(360f)
            .setDuration(380L)
            .setInterpolator(OvershootInterpolator(1.3f))
            .start()

        if (isExpanded) {
            isExpanded = false
            fanContainer?.animate()?.alpha(0f)?.setDuration(120L)?.withEndAction {
                fanContainer?.visibility = View.GONE
                fanContainer?.alpha = 1f
            }?.start()
        } else {
            isExpanded = true
            rebuildFanItems()
            val fan = fanContainer ?: return
            fan.visibility = View.VISIBLE
            for (i in 0 until fan.childCount) {
                val child = fan.getChildAt(i)
                child.alpha = 0f
                child.translationY = if (edge == AppSpaceEngine.BubbleEdge.BOTTOM) dp(16).toFloat() else -dp(16).toFloat()
                child.scaleX = 0.6f
                child.scaleY = 0.6f
                child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay((i * 40).toLong())
                    .setDuration(220L)
                    .setInterpolator(OvershootInterpolator(1.2f))
                    .start()
            }
        }
    }

    private fun rebuildFanItems() {
        val fan = fanContainer ?: return
        fan.removeAllViews()
        val sessions = AppSpaceEngine.getOpenSessions()
        if (sessions.isEmpty()) {
            stopSelf()
            return
        }
        val circleSz = dp(CIRCLE_SIZE_DP)
        val iconSz = dp(ICON_ART_DP)

        val addHub = {
            val hubBtn = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(circleSz, circleSz).apply {
                    if (edge == AppSpaceEngine.BubbleEdge.BOTTOM) bottomMargin = dp(8)
                    else topMargin = dp(0)
                }
                elevation = dp(4).toFloat()
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ColorUtils.setAlphaComponent(themePrimaryColor, 225))
                    setStroke(dp(1), ColorUtils.setAlphaComponent(Color.WHITE, 130))
                }
                contentDescription = "Open XtraSpace"
                setOnClickListener {
                    hideBubbleToArrow()
                    startActivity(
                        Intent(this@XtraSpaceBubbleService, AppSpaceActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                    )
                }
            }
            hubBtn.addView(ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
                setImageResource(R.drawable.ic_app_space_24)
                setColorFilter(Color.WHITE)
            })
            fan.addView(hubBtn)
        }

        if (edge == AppSpaceEngine.BubbleEdge.BOTTOM) addHub()

        sessions.take(6).forEach { session ->
            val slot = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(circleSz, circleSz).apply {
                    bottomMargin = dp(8)
                }
                clipChildren = false
                clipToPadding = false
                elevation = dp(6).toFloat()
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ColorUtils.setAlphaComponent(Color.parseColor("#242B42"), 215))
                    setStroke(dp(1), ColorUtils.setAlphaComponent(Color.WHITE, 120))
                }
                contentDescription = session.label
            }
            val iconBmp = ShortcutIconStudio.loadCrispCloneDisplayBitmap(
                context = this,
                packageName = session.packageName,
                sizePx = 192,
                fallbackEyeColor = themePrimaryColor
            )
            slot.addView(ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER)
                scaleType = ImageView.ScaleType.FIT_CENTER
                if (iconBmp != null) {
                    setImageBitmap(iconBmp)
                } else {
                    setImageResource(R.drawable.ic_app_space_24)
                }
            })
            if (AppSpaceEngine.hasPendingNotification(session.packageName)) {
                slot.addView(XtraSpaceNotificationListener.createRedBellBadgeView(this, sizeDp = 16))
            }
            slot.setOnClickListener {
                hideBubbleToArrow()
                scope.launch {
                    AppSpaceEngine.launchClonedApp(
                        context = applicationContext,
                        packageName = session.packageName,
                        userId = session.userId,
                        autoUnhide = true,
                        isStandalone = session.isStandalone,
                        asDocumentCard = true,
                        freeformWindow = session.inFreeform
                    )
                    updateMainBellBadge()
                }
            }
            slot.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                scheduleAutoTuck(7000L)
                scope.launch {
                    AppSpaceEngine.closeOpenSession(session, context = applicationContext)
                    rebuildFanItems()
                    updateMainBellBadge()
                }
                true
            }
            fan.addView(slot)
        }

        if (edge != AppSpaceEngine.BubbleEdge.BOTTOM) addHub()
    }

    private fun detachViews() {
        arrowView?.let { runCatching { wm.removeView(it) } }
        bubbleRoot?.let { runCatching { wm.removeView(it) } }
        dismissZone?.let { runCatching { wm.removeView(it) } }
        arrowView = null
        bubbleRoot = null
        dismissZone = null
    }

    private class RoundedArrowView(context: Context) : View(context) {
        var edge: AppSpaceEngine.BubbleEdge = AppSpaceEngine.BubbleEdge.RIGHT
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3.8f * context.resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            setShadowLayer(
                3.5f * context.resources.displayMetrics.density,
                0f,
                1f * context.resources.displayMetrics.density,
                ColorUtils.setAlphaComponent(Color.BLACK, 165)
            )
        }
        private val path = android.graphics.Path()

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val d = resources.displayMetrics.density
            val arm = 8.5f * d
            val depth = 6.5f * d
            path.reset()
            when (edge) {
                AppSpaceEngine.BubbleEdge.RIGHT -> {
                    path.moveTo(cx + depth * 0.5f, cy - arm)
                    path.lineTo(cx - depth * 0.5f, cy)
                    path.lineTo(cx + depth * 0.5f, cy + arm)
                }
                AppSpaceEngine.BubbleEdge.LEFT -> {
                    path.moveTo(cx - depth * 0.5f, cy - arm)
                    path.lineTo(cx + depth * 0.5f, cy)
                    path.lineTo(cx - depth * 0.5f, cy + arm)
                }
                AppSpaceEngine.BubbleEdge.BOTTOM -> {
                    path.moveTo(cx - arm, cy + depth * 0.5f)
                    path.lineTo(cx, cy - depth * 0.5f)
                    path.lineTo(cx + arm, cy + depth * 0.5f)
                }
            }
            canvas.drawPath(path, paint)
        }
    }

    companion object {
        private const val CIRCLE_SIZE_DP = 48
        private const val ICON_ART_DP = 32
        private const val CHANNEL_ID = "xtra_space_bubble_channel"
        private const val NOTIF_ID = 4107
        const val ACTION_STOP = "moe.shizuku.manager.cloner.ACTION_STOP_BUBBLE"

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            if (AppSpaceEngine.getOpenSessions().isEmpty()) return
            val intent = Intent(context, XtraSpaceBubbleService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, XtraSpaceBubbleService::class.java)) }
        }
    }
}
