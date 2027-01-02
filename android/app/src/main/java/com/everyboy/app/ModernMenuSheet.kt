package com.everyboy.app

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Modern dark-glass bottom sheet menu tailored to the active EveryBoy console.
 */
class ModernMenuSheet(
    context: Context,
    private val console: ConsoleType,
    private val romLoaded: Boolean,
    private val romTitle: String,
    private val biosReady: Boolean,
    private val actions: List<MenuAction>
) : Dialog(context) {

    data class MenuAction(
        val icon: String,
        val title: String,
        val subtitle: String,
        val badge: String? = null,
        val badgeAccent: Int? = null,
        val toggleState: Boolean? = null,
        val highlightColor: Int? = null,
        val onClick: () -> Unit
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)

        val accentHex = when (console) {
            ConsoleType.DMG -> "#9BBC0F"
            ConsoleType.MGB -> "#9FA4A8"
            ConsoleType.GBL -> "#3AC4BE"
            ConsoleType.GBC -> "#9D76D6"
            ConsoleType.SGB -> "#7F6CC4"
            ConsoleType.SGB2 -> "#4A90E2"
            ConsoleType.GBA -> "#E03A49"
            ConsoleType.GBA_OG -> "#6E5EC2"
            ConsoleType.GBA_MICRO -> "#9AA1AC"
        }
        val accent = Color.parseColor(accentHex)

        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(22))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadii = floatArrayOf(
                    dp(28).toFloat(), dp(28).toFloat(),
                    dp(28).toFloat(), dp(28).toFloat(),
                    0f, 0f, 0f, 0f
                )
                setColor(Color.parseColor("#F517151E"))
                setStroke(dp(1), Color.parseColor("#38FFFFFF"))
            }
        }

        // Drag handle pill
        sheet.addView(View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#55FFFFFF"))
            }
        }, LinearLayout.LayoutParams(dp(42), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(16)
        })

        // Header card
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#24202D"))
                setStroke(dp(1), Color.argb(110, Color.red(accent), Color.green(accent), Color.blue(accent)))
            }
        }

        val consoleBadge = TextView(context).apply {
            text = console.shortName
            setTextColor(if (console == ConsoleType.DMG) Color.parseColor("#18220D") else Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(accent)
            }
        }
        header.addView(consoleBadge, LinearLayout.LayoutParams(dp(46), dp(40)).apply {
            rightMargin = dp(12)
        })

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleCol.addView(TextView(context).apply {
            text = if (romLoaded) romTitle else console.fullName
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
        })
        titleCol.addView(TextView(context).apply {
            text = when {
                romLoaded -> "${console.fullName} • Playing"
                biosReady -> "Startup BIOS Active • Tap screen or load ROM"
                else -> "${console.biosFileName} Missing"
            }
            setTextColor(Color.parseColor("#ABA4B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 1
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // Live status dot
        header.addView(View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (biosReady) "#3DDC84" else "#F2A93B"))
            }
        }, LinearLayout.LayoutParams(dp(10), dp(10)).apply {
            leftMargin = dp(8)
        })

        sheet.addView(header, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        // Scrollable action list
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        for (item in actions) {
            val rowBgColor = item.highlightColor?.let {
                Color.argb(46, Color.red(it), Color.green(it), Color.blue(it))
            } ?: Color.parseColor("#1FFFFFFF")
            val rowStrokeColor = item.highlightColor?.let {
                Color.argb(120, Color.red(it), Color.green(it), Color.blue(it))
            } ?: Color.parseColor("#1AFFFFFF")

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(rowBgColor)
                    setStroke(dp(1), rowStrokeColor)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dismiss()
                    item.onClick()
                }
            }

            // Icon pill
            val iconView = TextView(context).apply {
                text = item.icon
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(11).toFloat()
                    setColor(Color.parseColor("#2AFFFFFF"))
                }
            }
            row.addView(iconView, LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                rightMargin = dp(12)
            })

            // Text stack
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            textCol.addView(TextView(context).apply {
                text = item.title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            })
            textCol.addView(TextView(context).apply {
                text = item.subtitle
                setTextColor(Color.parseColor("#AEA7BC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            })
            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            // Optional toggle pill or badge
            if (item.toggleState != null) {
                val on = item.toggleState
                val pill = TextView(context).apply {
                    text = if (on) "ON" else "OFF"
                    setTextColor(if (on) Color.parseColor("#0F1E14") else Color.parseColor("#C7C1D1"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    letterSpacing = 0.06f
                    gravity = Gravity.CENTER
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(999).toFloat()
                        setColor(if (on) Color.parseColor("#3DDC84") else Color.parseColor("#33FFFFFF"))
                    }
                }
                row.addView(pill, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(8) })
            } else if (item.badge != null) {
                val bColor = item.badgeAccent ?: accent
                val badge = TextView(context).apply {
                    text = item.badge
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    letterSpacing = 0.06f
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(999).toFloat()
                        setColor(bColor)
                    }
                }
                row.addView(badge, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(8) })
            } else {
                row.addView(TextView(context).apply {
                    text = "›"
                    setTextColor(Color.parseColor("#8E879E"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(8) })
            }

            list.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }

        scroll.addView(list)
        sheet.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        setContentView(sheet)

        window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            win.setGravity(Gravity.BOTTOM)
            win.setDimAmount(0.55f)
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setWindowAnimations(android.R.style.Animation_InputMethod)
            WindowCompat.setDecorFitsSystemWindows(win, false)
            WindowInsetsControllerCompat(win, win.decorView).apply {
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
}
