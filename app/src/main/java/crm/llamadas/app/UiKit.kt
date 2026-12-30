package crm.llamadas.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch

/** Piezas de interfaz comunes: cabecera, tarjetas por sección, botones e interruptores. */
class UiKit(private val ctx: Context) {

    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(ctx, id)

    private val matchWrap get() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    /** Cabecera con degradado azul, logo y título. Devuelve la vista; topInset se aplica luego como padding. */
    fun header(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = ContextCompat.getDrawable(ctx, R.drawable.header_bg)
        setPadding(dp(20), dp(20), dp(20), dp(26))
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.logo_full)
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, 0, 0)
            addView(TextView(ctx).apply {
                text = "Llamadas CRM"
                textSize = 24f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFFFFFFFF.toInt())
            })
            addView(TextView(ctx).apply {
                text = "Tus llamadas y chats, listos para Dynamics 365"
                textSize = 14f
                setTextColor(0xCCFFFFFF.toInt())
            })
        })
    }

    /**
     * Tarjeta de sección con icono en círculo, número y título. Devuelve el contenedor
     * interior donde se añade el contenido.
     */
    fun section(parent: LinearLayout, iconRes: Int, step: String?, title: String, accent: Int = R.color.brand_blue): LinearLayout {
        val card = MaterialCardView(ctx).apply {
            radius = dp(20).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = 0xFFE1E7F0.toInt()
            setCardBackgroundColor(color(R.color.card))
            layoutParams = matchWrap.apply { setMargins(dp(16), dp(14), dp(16), 0) }
        }
        val inner = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bubble = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color(accent) and 0x00FFFFFF or 0x22000000)
            }
            addView(ImageView(ctx).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(color(accent))
            }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }
        head.addView(bubble, LinearLayout.LayoutParams(dp(42), dp(42)))
        head.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
            if (step != null) addView(TextView(ctx).apply {
                text = step.uppercase()
                textSize = 11f
                letterSpacing = 0.08f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(accent))
            })
            addView(TextView(ctx).apply {
                text = title
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(R.color.text))
            })
        })
        inner.addView(head)
        card.addView(inner)
        parent.addView(card)
        return inner
    }

    fun text(parent: LinearLayout, s: String = "", soft: Boolean = true, topDp: Int = 10): TextView = TextView(ctx).apply {
        text = s
        textSize = 14.5f
        setLineSpacing(0f, 1.15f)
        setTextColor(color(if (soft) R.color.text_soft else R.color.text))
        setPadding(0, dp(topDp), 0, 0)
    }.also { parent.addView(it) }

    /** Botón principal (relleno) o secundario (tonal). */
    fun button(parent: LinearLayout, label: String, iconRes: Int? = null, primary: Boolean = true, onClick: () -> Unit): MaterialButton {
        val b = MaterialButton(ctx).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            cornerRadius = dp(14)
            minHeight = dp(52)
            insetTop = 0
            insetBottom = 0
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding = dp(8)
            iconRes?.let { setIconResource(it) }
            if (!primary) {
                backgroundTintList = ColorStateList.valueOf(color(R.color.brand_blue_light))
                setTextColor(color(R.color.brand_blue_dark))
                iconTint = ColorStateList.valueOf(color(R.color.brand_blue_dark))
            }
            setOnClickListener { onClick() }
        }
        parent.addView(b, matchWrap.apply { topMargin = dp(12) })
        return b
    }

    fun switch(parent: LinearLayout, label: String, checked: Boolean): MaterialSwitch = MaterialSwitch(ctx).apply {
        text = label
        textSize = 15f
        isChecked = checked
        setTextColor(color(R.color.text))
        setPadding(0, dp(6), 0, dp(6))
    }.also { parent.addView(it, matchWrap.apply { topMargin = dp(6) }) }

    /** Caja de resultado con fondo suave. */
    fun resultBox(parent: LinearLayout): TextView = TextView(ctx).apply {
        textSize = 13.5f
        setTextColor(color(R.color.text))
        setLineSpacing(0f, 1.15f)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(color(R.color.bg))
        }
        visibility = android.view.View.GONE
    }.also { parent.addView(it, matchWrap.apply { topMargin = dp(12) }) }
}
