package moe.shizuku.manager.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.LayoutRes
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import moe.shizuku.manager.R
import rikka.core.ktx.unsafeLazy
import kotlin.math.abs

abstract class AppBarActivity : AppActivity() {

    protected val rootView: ViewGroup by unsafeLazy {
        findViewById<ViewGroup>(R.id.root)
    }

    private val toolbarContainer: AppBarLayout by unsafeLazy {
        findViewById<AppBarLayout>(R.id.toolbar_container)
    }

    private val toolbar: Toolbar by unsafeLazy {
        findViewById<Toolbar>(R.id.toolbar)
    }

    protected val appToolbar: Toolbar
        get() = toolbar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        super.setContentView(getLayoutId())

        setSupportActionBar(toolbar)
        moe.shizuku.manager.settings.AppIconManager.syncTaskDescription(this)
    }

    override fun onResume() {
        super.onResume()
        moe.shizuku.manager.settings.AppIconManager.syncTaskDescription(this)
        if (moe.shizuku.manager.ShizukuSettings.getKeepScreenOnInApp()) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    @LayoutRes
    open fun getLayoutId(): Int {
        return R.layout.appbar_activity
    }

    protected open val applyDefaultContentInsets: Boolean get() = true
    protected open val constrainWideContentWidth: Boolean get() = true
    protected open val enableCollapsibleSubHeader: Boolean get() = true

    override fun setContentView(layoutResID: Int) {
        val beforeCount = rootView.childCount
        layoutInflater.inflate(layoutResID, rootView, true)
        for (i in beforeCount until rootView.childCount) {
            val child = rootView.getChildAt(i)
            if (child !== toolbarContainer) {
                maybeAttachCollapsibleSubHeader(child)
                configureContentForFoldableAndEdgeToEdge(child)
            }
        }
        rootView.bringChildToFront(toolbarContainer)
    }

    override fun setContentView(view: View?) {
        val lp: ViewGroup.LayoutParams = if (rootView is androidx.coordinatorlayout.widget.CoordinatorLayout) {
            androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                behavior = AppBarLayout.ScrollingViewBehavior()
            }
        } else {
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        setContentView(view, lp)
    }

    override fun setContentView(view: View?, params: ViewGroup.LayoutParams?) {
        rootView.addView(view, 0, params)
        if (view != null && view !== toolbarContainer) {
            maybeAttachCollapsibleSubHeader(view)
            configureContentForFoldableAndEdgeToEdge(view)
        }
        rootView.bringChildToFront(toolbarContainer)
    }

    /**
     * Automatically upgrades any module layout that places header controls/cards directly
     * beneath the AppBar above a scrolling RecyclerView or NestedScrollView:
     * - Syncs its background color live with AppBarLayout's lifted scroll tint (no dark seam).
     * - Adds a compact indicator-arrow handle bar (tap or swipe up/down to collapse/expand).
     * - Auto-collapses smoothly when scrolling down so the list gets full vertical space.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun maybeAttachCollapsibleSubHeader(content: View) {
        if (!enableCollapsibleSubHeader) return
        val container = content as? LinearLayout ?: return
        if (container.orientation != LinearLayout.VERTICAL || container.childCount < 2) return
        if (container.id == R.id.home_container) return

        // Find the primary scrolling list child (weighted RecyclerView or NestedScrollView)
        var scrollIdx = -1
        for (i in 1 until container.childCount) {
            val c = container.getChildAt(i)
            val lp = c.layoutParams as? LinearLayout.LayoutParams
            val isWeightedScroll = (c is RecyclerView || c is NestedScrollView) &&
                lp != null && (lp.weight > 0f || lp.height == ViewGroup.LayoutParams.MATCH_PARENT)
            if (isWeightedScroll) {
                scrollIdx = i
                break
            }
        }
        if (scrollIdx <= 0) return

        // Collect all header children above the scrolling view (leave LinearProgressIndicator outside)
        val headerViews = mutableListOf<View>()
        for (i in 0 until scrollIdx) {
            val child = container.getChildAt(i)
            if (child !is LinearProgressIndicator) {
                headerViews.add(child)
            }
        }
        if (headerViews.isEmpty()) return

        val scrollTarget = container.getChildAt(scrollIdx)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val baseSurfaceColor = MaterialColors.getColor(
            this,
            android.R.attr.colorBackground,
            Color.TRANSPARENT
        )
        val liftedSurfaceColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainer,
            baseSurfaceColor
        )
        val arrowTint = MaterialColors.getColor(
            this,
            android.R.attr.textColorSecondary,
            Color.GRAY
        )

        val headerShell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(baseSurfaceColor)
        }

        val collapsibleBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            clipChildren = true
            clipToPadding = true
        }

        // Reparent header children into collapsibleBody preserving exact LayoutParams & IDs
        for (hv in headerViews) {
            val lp = hv.layoutParams
            container.removeView(hv)
            collapsibleBody.addView(hv, lp)
        }

        // Sleek indicator-arrow handle bar (tap or swipe up/down)
        val arrowView = ImageView(this).apply {
            setImageResource(R.drawable.ic_drawer_chevron_down_24)
            setColorFilter(arrowTint)
            alpha = 0.72f
            rotation = 180f // Points UP when expanded (ready to collapse)
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(16), Gravity.CENTER)
        }

        val handleBar = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(26)
            )
            isClickable = true
            isFocusable = true
            contentDescription = "Collapse or expand header controls"
            addView(arrowView)
        }

        headerShell.addView(collapsibleBody)
        headerShell.addView(handleBar)
        container.addView(headerShell, 0)

        var isExpanded = true
        var activeAnim: ValueAnimator? = null
        var isCurrentlyLifted = false

        fun applyHeaderTint(lifted: Boolean, explicitColor: Int? = null) {
            isCurrentlyLifted = lifted
            val targetColor = explicitColor ?: if (lifted) liftedSurfaceColor else baseSurfaceColor
            headerShell.setBackgroundColor(targetColor)
        }

        fun setExpanded(expand: Boolean, animate: Boolean = true) {
            if (isExpanded == expand && activeAnim == null) return
            isExpanded = expand
            activeAnim?.cancel()

            arrowView.animate()
                .rotation(if (expand) 180f else 0f)
                .setDuration(if (animate) 200L else 0L)
                .start()

            if (!animate) {
                collapsibleBody.visibility = if (expand) View.VISIBLE else View.GONE
                collapsibleBody.alpha = if (expand) 1f else 0f
                collapsibleBody.layoutParams = collapsibleBody.layoutParams.apply {
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                }
                return
            }

            val widthSpec = View.MeasureSpec.makeMeasureSpec(
                headerShell.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
                View.MeasureSpec.EXACTLY
            )
            val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            collapsibleBody.measure(widthSpec, heightSpec)
            val targetFullHeight = collapsibleBody.measuredHeight.coerceAtLeast(1)

            val startHeight = if (collapsibleBody.visibility == View.VISIBLE) {
                collapsibleBody.height.takeIf { it > 0 } ?: targetFullHeight
            } else {
                0
            }
            val endHeight = if (expand) targetFullHeight else 0

            if (expand) {
                collapsibleBody.visibility = View.VISIBLE
            }

            activeAnim = ValueAnimator.ofInt(startHeight, endHeight).apply {
                duration = 220L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val h = anim.animatedValue as Int
                    collapsibleBody.layoutParams = collapsibleBody.layoutParams.apply {
                        height = h
                    }
                    collapsibleBody.alpha = (h.toFloat() / targetFullHeight.toFloat()).coerceIn(0f, 1f)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        activeAnim = null
                        if (expand) {
                            collapsibleBody.layoutParams = collapsibleBody.layoutParams.apply {
                                height = ViewGroup.LayoutParams.WRAP_CONTENT
                            }
                            collapsibleBody.alpha = 1f
                        } else {
                            collapsibleBody.visibility = View.GONE
                        }
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        activeAnim = null
                    }
                })
                start()
            }
        }

        // Tap or vertical swipe on the handle bar toggles collapse/expand
        var touchStartY = 0f
        var touchStartX = 0f
        val swipeThreshold = dp(20).toFloat()
        handleBar.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchStartY = ev.rawY
                    touchStartX = ev.rawX
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dy = ev.rawY - touchStartY
                    val dx = ev.rawX - touchStartX
                    if (abs(dy) >= swipeThreshold && abs(dy) > abs(dx)) {
                        if (dy < 0f && isExpanded) setExpanded(false, animate = true)
                        else if (dy > 0f && !isExpanded) setExpanded(true, animate = true)
                    } else if (abs(dy) < swipeThreshold && abs(dx) < swipeThreshold) {
                        v.performClick()
                        setExpanded(!isExpanded, animate = true)
                    }
                    true
                }
                else -> false
            }
        }

        // Also allow vertical swipe-up directly on the sub-header to collapse it smoothly
        var bodySwipeStartY = 0f
        collapsibleBody.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    bodySwipeStartY = ev.rawY
                    false
                }
                MotionEvent.ACTION_UP -> {
                    val dy = ev.rawY - bodySwipeStartY
                    if (dy < -dp(36) && isExpanded) {
                        setExpanded(false, animate = true)
                    }
                    false
                }
                else -> false
            }
        }

        // Match AppBarLayout's lifted color live during scroll!
        toolbarContainer.setLiftOnScrollTargetView(scrollTarget)
        toolbarContainer.addLiftOnScrollListener { _, backgroundColor ->
            applyHeaderTint(toolbarContainer.isLifted, backgroundColor)
        }

        // Auto-collapse on deliberate downward scroll + keep lifted header tint synced without scroll jitter
        val collapseScrollThreshold = dp(40)
        var downwardAccum = 0

        if (scrollTarget is RecyclerView) {
            scrollTarget.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val scrolled = rv.canScrollVertically(-1)
                    if (toolbarContainer.isLifted != scrolled) {
                        toolbarContainer.isLifted = scrolled
                    }
                    if (!scrolled && isCurrentlyLifted) {
                        applyHeaderTint(false)
                    } else if (scrolled && !isCurrentlyLifted) {
                        applyHeaderTint(true)
                    }

                    // Never trigger collapse mid-animation or during upward/settling scroll (prevents jitter)
                    if (activeAnim != null) {
                        downwardAccum = 0
                        return
                    }
                    if (dy > 0 && rv.scrollState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        downwardAccum += dy
                        if (isExpanded && downwardAccum >= collapseScrollThreshold) {
                            downwardAccum = 0
                            setExpanded(false, animate = true)
                        }
                    } else if (dy <= 0) {
                        downwardAccum = 0
                    }
                }
            })
        } else if (scrollTarget is NestedScrollView) {
            scrollTarget.setOnScrollChangeListener(
                NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                    val scrolled = scrollY > 0
                    if (toolbarContainer.isLifted != scrolled) {
                        toolbarContainer.isLifted = scrolled
                    }
                    if (scrolled != isCurrentlyLifted) {
                        applyHeaderTint(scrolled)
                    }
                    if (activeAnim != null) {
                        downwardAccum = 0
                        return@OnScrollChangeListener
                    }
                    val dy = scrollY - oldScrollY
                    if (dy > 0) {
                        downwardAccum += dy
                        if (isExpanded && downwardAccum >= collapseScrollThreshold) {
                            downwardAccum = 0
                            setExpanded(false, animate = true)
                        }
                    } else if (dy < 0) {
                        downwardAccum = 0
                    }
                }
            )
        }
    }

    private fun configureContentForFoldableAndEdgeToEdge(content: View) {
        if (!applyDefaultContentInsets) return

        val initLeft = content.paddingLeft
        val initTop = content.paddingTop
        val initRight = content.paddingRight
        val initBottom = content.paddingBottom

        // On wide unfolded foldable inner displays (e.g. Pixel 11 Pro Fold ~790-840dp) or tablets,
        // add balanced horizontal breathing room so single-column sub-screens never look overly stretched.
        val wideSideBonusPx = if (constrainWideContentWidth) {
            val widthDp = resources.configuration.screenWidthDp
            val density = resources.displayMetrics.density
            if (widthDp > 680) {
                (((widthDp - 680) / 2f).coerceAtMost(84f) * density).toInt()
            } else {
                0
            }
        } else {
            0
        }

        if (content is ViewGroup) {
            content.clipToPadding = false
        }

        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(
                initLeft + sys.left + wideSideBonusPx,
                initTop,
                initRight + sys.right + wideSideBonusPx,
                initBottom + sys.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(content)
    }
}

abstract class AppBarFragmentActivity : AppBarActivity() {

    abstract fun createFragment(): Fragment

    override fun getLayoutId(): Int = R.layout.appbar_fragment_activity

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.fragment_container, createFragment())
                .commit()
        }
    }

}
