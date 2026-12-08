package org.liaocl.careeyes.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.liaocl.careeyes.R

/**
 * Non-intrusive break reminder drawn as a small bar on top of whatever the user is doing.
 *
 * The window never takes focus, so the app underneath keeps working and the bar only reacts to
 * touches on itself. [show] and [hide] may be called from any thread; they hop to the main
 * thread themselves. Every failure is swallowed: the overlay permission may be revoked, or the
 * window may already be gone with the process.
 */
class ReminderBar(context: Context) {

    // The application context keeps a long-lived overlay from pinning an activity.
    private val appContext: Context = context.applicationContext
    private val themedContext: Context = ContextThemeWrapper(appContext, R.style.Theme_CareEyes)
    private val windowManager: WindowManager? = appContext.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var view: View? = null
    private val autoDismiss = Runnable { hideNow() }

    /**
     * Replaces any visible bar with a new one showing [title] and two actions.
     *
     * The bar disappears on its own after [autoDismissMs] unless the user taps something first.
     * Pass `animate = false` on e-ink screens, where a fade would just ghost the panel.
     *
     * Returns true when the bar was added to the window. Must be called on the main thread for the
     * result to be meaningful: a call from another thread is posted and returns false, because the
     * outcome is not known yet.
     */
    fun show(
        title: String,
        primary: String,
        secondary: String,
        onPrimary: () -> Unit,
        onSecondary: () -> Unit,
        onContentClick: () -> Unit,
        autoDismissMs: Long = 8_000L,
        animate: Boolean = true,
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post {
                showNow(
                    title, primary, secondary, onPrimary, onSecondary, onContentClick,
                    autoDismissMs, animate,
                )
            }
            return false
        }
        return showNow(
            title, primary, secondary, onPrimary, onSecondary, onContentClick, autoDismissMs, animate,
        )
    }

    private fun showNow(
        title: String,
        primary: String,
        secondary: String,
        onPrimary: () -> Unit,
        onSecondary: () -> Unit,
        onContentClick: () -> Unit,
        autoDismissMs: Long,
        animate: Boolean,
    ): Boolean {
        hideNow()
        // Without the overlay permission addView() only throws; bail out before building anything.
        if (!Settings.canDrawOverlays(appContext)) return false
        val manager = windowManager ?: return false
        val root = buildView(title, primary, secondary, onPrimary, onSecondary, onContentClick)
        val added = runCatching { manager.addView(root, buildLayoutParams()) }.isSuccess
        if (!added) return false
        view = root
        if (animate) {
            root.alpha = 0f
            root.animate().alpha(1f).setDuration(FADE_IN_MS).start()
        }
        handler.removeCallbacks(autoDismiss)
        handler.postDelayed(autoDismiss, autoDismissMs.coerceAtLeast(0L))
        return true
    }

    /** Removes the bar if one is visible; safe to call when nothing is shown. */
    fun hide() = onMain { hideNow() }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post(block)
    }

    private fun hideNow() {
        handler.removeCallbacks(autoDismiss)
        val current = view ?: return
        view = null
        current.animate().cancel()
        runCatching { windowManager?.removeView(current) }
    }

    private fun hideThen(action: () -> Unit) {
        hideNow()
        action()
    }

    private fun buildView(
        title: String,
        primary: String,
        secondary: String,
        onPrimary: () -> Unit,
        onSecondary: () -> Unit,
        onContentClick: () -> Unit,
    ): View {
        val padding = dp(16)
        val root = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(BAR_COLOR)
                cornerRadius = dp(14).toFloat()
            }
            setPadding(padding, padding, padding, padding)
            isClickable = true
            setOnClickListener { hideThen(onContentClick) }
        }

        val titleView = TextView(themedContext).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TITLE_SP)
        }

        val actions = LinearLayout(themedContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        actions.addView(
            buildButton(primary) { hideThen(onPrimary) },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        actions.addView(
            buildButton(secondary) { hideThen(onSecondary) },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        root.addView(
            titleView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        root.addView(
            actions,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )
        return root
    }

    // Borderless buttons keep white text readable on the dark bar without depending on the
    // accent colour of whatever theme the host process happens to run with.
    private fun buildButton(label: String, onClick: () -> Unit): Button =
        Button(themedContext, null, android.R.attr.borderlessButtonStyle).apply {
            text = label
            setTextColor(Color.WHITE)
            setOnClickListener { onClick() }
        }

    private fun buildLayoutParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        horizontalMargin = 0.06f
        y = statusBarHeight() + dp(8)
    }

    // The bar has to clear the status bar, and an overlay window has no insets to read at build
    // time, so the platform dimension is the only value available here.
    @SuppressLint("InternalInsetResource", "DiscouragedApi")
    private fun statusBarHeight(): Int {
        val id = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) appContext.resources.getDimensionPixelSize(id) else 0
    }

    private fun dp(value: Int): Int = (value * appContext.resources.displayMetrics.density).toInt()

    private companion object {
        const val BAR_COLOR = 0xF0181B1F.toInt()
        const val TITLE_SP = 15f
        const val FADE_IN_MS = 150L
    }
}
