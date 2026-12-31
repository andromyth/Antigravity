package com.antigravity.app.ui

import android.animation.ObjectAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.antigravity.app.R

/**
 * OpenCode-style bottom sheet presentation: edge-to-edge rounded panel,
 * grab handle, dimmed scrim, palette-aware surfaces, and thumb-first pills.
 */
class AppSheet private constructor(private val act: Activity) {

  companion object {
    const val PRIMARY = 0
    const val QUIET = 1
    const val DANGER = 2

    fun show(activity: Activity, title: String, subtitle: String? = null): AppSheet? {
      if (activity.isFinishing || activity.isDestroyed) return null
      return AppSheet(activity).apply { open(title, subtitle) }
    }

    fun dp(activity: Activity, value: Int): Int =
      (value * activity.resources.displayMetrics.density).toInt()

    fun haptic(view: View) {
      runCatching { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
    }

    fun attachPress(view: View) {
      view.setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
          MotionEvent.ACTION_DOWN -> {
            v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start()
          }
          MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
          }
        }
        false
      }
    }
  }

  private var dialog: Dialog? = null
  private lateinit var panel: LinearLayout
  private lateinit var body: LinearLayout
  private lateinit var pillsContainer: LinearLayout
  private var onDismissCb: (() -> Unit)? = null
  private var dismissed = false

  private fun open(title: String, subtitle: String?) {
    val dlg = Dialog(act)
    dialog = dlg
    dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val w = dlg.window ?: return
    w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    w.setDimAmount(0f)
    w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

    val root = FrameLayout(act)
    val scrim = View(act).apply {
      setBackgroundColor(Color.argb(150, 0, 0, 0))
      setOnClickListener { dismiss() }
    }
    root.addView(scrim, FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    ))

    val surfaceColor = act.getColor(R.color.sheet_bg)
    val strokeColor = act.getColor(R.color.card_stroke)
    val textPrimary = act.getColor(R.color.on_background)
    val textSecondary = act.getColor(R.color.text_secondary)

    panel = LinearLayout(act).apply {
      orientation = LinearLayout.VERTICAL
      background = GradientDrawable().apply {
        setColor(surfaceColor)
        val r = dp(act, 26).toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        setStroke(dp(act, 1), strokeColor)
      }
      val pad = dp(act, 18)
      setPadding(pad, dp(act, 10), pad, dp(act, 18))
      isClickable = true
    }

    val screenW = act.resources.displayMetrics.widthPixels
    val panelWidth = if (screenW >= dp(act, 720)) dp(act, 680) else ViewGroup.LayoutParams.MATCH_PARENT
    val plp = FrameLayout.LayoutParams(panelWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
      gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
    }
    root.addView(panel, plp)

    // Grab handle
    val handle = View(act).apply {
      background = GradientDrawable().apply {
        setColor(strokeColor)
        cornerRadius = dp(act, 2).toFloat()
      }
    }
    panel.addView(handle, LinearLayout.LayoutParams(dp(act, 38), dp(act, 4)).apply {
      gravity = Gravity.CENTER_HORIZONTAL
      bottomMargin = dp(act, 12)
    })

    // Title
    val tvTitle = TextView(act).apply {
      text = title
      textSize = 19f
      setTypeface(typeface, Typeface.BOLD)
      setTextColor(textPrimary)
    }
    panel.addView(tvTitle)

    if (!subtitle.isNullOrBlank()) {
      val tvSub = TextView(act).apply {
        text = subtitle
        textSize = 12f
        setTextColor(textSecondary)
        setPadding(0, dp(act, 3), 0, 0)
      }
      panel.addView(tvSub)
    }

    val scroll = ScrollView(act).apply {
      isVerticalScrollBarEnabled = true
    }
    body = LinearLayout(act).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(0, dp(act, 10), 0, dp(act, 6))
    }
    scroll.addView(body)
    val maxBodyH = (act.resources.displayMetrics.heightPixels * 0.56f).toInt()
    panel.addView(scroll, LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
      // Constrain body scroll height dynamically on layout if needed
    })
    scroll.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
      if (bottom - top > maxBodyH) {
        v.layoutParams = (v.layoutParams as LinearLayout.LayoutParams).apply { height = maxBodyH }
      }
    }

    pillsContainer = LinearLayout(act).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(0, dp(act, 6), 0, 0)
    }
    panel.addView(pillsContainer)

    dlg.setContentView(root)
    SystemBars.applyInsetsPadding(panel, applyTop = false)
    dlg.setOnDismissListener {
      if (!dismissed) {
        dismissed = true
        onDismissCb?.invoke()
      }
    }
    dlg.show()

    panel.translationY = dp(act, 160).toFloat()
    panel.alpha = 0f
    panel.animate().translationY(0f).alpha(1f).setDuration(190).start()
    scrim.alpha = 0f
    scrim.animate().alpha(1f).setDuration(190).start()
  }

  fun onDismiss(cb: () -> Unit): AppSheet {
    onDismissCb = cb
    return this
  }

  fun msg(text: String): AppSheet {
    val tv = TextView(act).apply {
      this.text = text
      textSize = 13f
      setTextColor(act.getColor(R.color.text_secondary))
      setPadding(0, dp(act, 2), 0, dp(act, 8))
      setLineSpacing(dp(act, 2).toFloat(), 1f)
    }
    body.addView(tv)
    return this
  }

  fun addView(view: View): AppSheet {
    body.addView(view)
    return this
  }

  fun row(
    icon: String,
    title: String,
    subtitle: String? = null,
    accentColor: Int = act.getColor(R.color.primary),
    active: Boolean = false,
    onClick: () -> Unit
  ): AppSheet {
    val rowBox = LinearLayout(act).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      val p = dp(act, 12)
      setPadding(p, dp(act, 10), p, dp(act, 10))
      background = GradientDrawable().apply {
        setColor(if (active) act.getColor(R.color.primary_container) else act.getColor(R.color.surface))
        cornerRadius = dp(act, 14).toFloat()
        setStroke(dp(act, 1), if (active) accentColor else act.getColor(R.color.card_stroke))
      }
      isClickable = true
      isFocusable = true
      setOnClickListener {
        haptic(it)
        onClick()
      }
    }
    attachPress(rowBox)

    val disc = TextView(act).apply {
      text = icon
      textSize = 15f
      setTextColor(accentColor)
      gravity = Gravity.CENTER
      background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.argb(32, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
      }
    }
    val dSize = dp(act, 34)
    rowBox.addView(disc, LinearLayout.LayoutParams(dSize, dSize).apply {
      marginEnd = dp(act, 12)
    })

    val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    val tvT = TextView(act).apply {
      text = title
      textSize = 14f
      setTypeface(typeface, Typeface.BOLD)
      setTextColor(act.getColor(R.color.on_background))
      maxLines = 1
    }
    col.addView(tvT)
    if (!subtitle.isNullOrBlank()) {
      val tvS = TextView(act).apply {
        text = subtitle
        textSize = 12f
        setTextColor(act.getColor(R.color.text_secondary))
        maxLines = 2
      }
      col.addView(tvS)
    }
    rowBox.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

    if (active) {
      val check = TextView(act).apply {
        text = "✓"
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(accentColor)
        setPadding(dp(act, 8), 0, 0, 0)
      }
      rowBox.addView(check)
    }

    body.addView(rowBox, LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(act, 8) })
    return this
  }

  fun input(hint: String, initial: String = ""): EditText {
    val et = EditText(act).apply {
      this.hint = hint
      setText(initial)
      if (initial.isNotEmpty()) setSelection(initial.length)
      textSize = 14f
      setTextColor(act.getColor(R.color.on_background))
      setHintTextColor(act.getColor(R.color.text_secondary))
      val p = dp(act, 14)
      setPadding(p, dp(act, 12), p, dp(act, 12))
      background = GradientDrawable().apply {
        setColor(act.getColor(R.color.surface))
        cornerRadius = dp(act, 14).toFloat()
        setStroke(dp(act, 1), act.getColor(R.color.card_stroke))
      }
    }
    body.addView(et, LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(act, 10) })
    return et
  }

  fun pill(label: String, kind: Int = PRIMARY, autoDismiss: Boolean = true, onClick: (() -> Unit)? = null): AppSheet {
    val bgCol: Int
    val txtCol: Int
    val strokeCol: Int
    when (kind) {
      PRIMARY -> {
        bgCol = act.getColor(R.color.primary)
        txtCol = act.getColor(R.color.on_primary)
        strokeCol = bgCol
      }
      DANGER -> {
        bgCol = Color.argb(30, 224, 122, 122)
        txtCol = act.getColor(R.color.error)
        strokeCol = act.getColor(R.color.error)
      }
      else -> {
        bgCol = act.getColor(R.color.surface)
        txtCol = act.getColor(R.color.on_background)
        strokeCol = act.getColor(R.color.card_stroke)
      }
    }

    val btn = TextView(act).apply {
      text = label
      textSize = 14f
      setTypeface(typeface, Typeface.BOLD)
      setTextColor(txtCol)
      gravity = Gravity.CENTER
      minHeight = dp(act, 46)
      background = GradientDrawable().apply {
        setColor(bgCol)
        cornerRadius = dp(act, 23).toFloat()
        setStroke(dp(act, 1), strokeCol)
      }
      isClickable = true
      isFocusable = true
      setOnClickListener {
        haptic(it)
        if (autoDismiss) dismiss()
        onClick?.invoke()
      }
    }
    attachPress(btn)
    pillsContainer.addView(btn, LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(act, 8) })
    return this
  }

  fun dismiss() {
    if (dismissed) return
    dismissed = true
    runCatching { dialog?.dismiss() }
    onDismissCb?.invoke()
  }
}
