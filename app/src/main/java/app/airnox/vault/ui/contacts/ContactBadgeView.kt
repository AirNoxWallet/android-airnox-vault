package app.airnox.vault.ui.contacts

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import app.airnox.vault.R
import app.airnox.vault.ui.address.labelColourOf
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/** A contact's badge: its icon in its colour over a wash of that colour. A contact with no colour, or one that does not
 * parse, takes the tertiary text colour on the alternate surface; one with no icon shows the address card. Main thread
 * only. */
class ContactBadgeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {

    init {
        if (drawable == null) show(color = "", icon = "")
    }

    /** Shows [icon] (a contact icon id, or "") in [color] ("#RRGGBB", or ""). */
    fun show(color: String, icon: String) {
        setImageResource(contactIconOf(icon) ?: R.drawable.ic_address_card)
        val own = labelColourOf(color)
        val glyph = own ?: MaterialColors.getColor(this, R.attr.anxColorTextTertiary)
        imageTintList = ColorStateList.valueOf(glyph)
        val wash = if (own == null) {
            MaterialColors.getColor(this, R.attr.anxColorSurfaceAlt)
        } else {
            ColorUtils.setAlphaComponent(own, (ResourcesCompat.getFloat(resources, R.dimen.wash_badge) * OPAQUE).roundToInt())
        }
        backgroundTintList = ColorStateList.valueOf(wash)
    }

    private companion object {
        const val OPAQUE = 255
    }
}

/** The drawable of the contact icon [id], or null for an id outside the set ("" among them). */
@DrawableRes
internal fun contactIconOf(id: String): Int? = when (id) {
    "heart" -> R.drawable.ic_contact_heart
    "star" -> R.drawable.ic_contact_star
    "globe" -> R.drawable.ic_contact_globe
    "gift" -> R.drawable.ic_contact_gift
    "shield-alt" -> R.drawable.ic_contact_shield_alt
    "landmark" -> R.drawable.ic_contact_landmark
    "coins" -> R.drawable.ic_contact_coins
    "credit-card" -> R.drawable.ic_contact_credit_card
    "piggy-bank" -> R.drawable.ic_contact_piggy_bank
    "money-bill-wave" -> R.drawable.ic_contact_money_bill_wave
    "wallet" -> R.drawable.ic_contact_wallet
    "gamepad" -> R.drawable.ic_contact_gamepad
    "robot" -> R.drawable.ic_contact_robot
    "user-secret" -> R.drawable.ic_contact_user_secret
    "calendar" -> R.drawable.ic_contact_calendar
    "leaf" -> R.drawable.ic_contact_leaf
    "fire-alt" -> R.drawable.ic_contact_fire_alt
    "snowflake" -> R.drawable.ic_contact_snowflake
    "dice-d6" -> R.drawable.ic_contact_dice_d6
    "suitcase" -> R.drawable.ic_contact_suitcase
    "bolt" -> R.drawable.ic_contact_bolt
    "balance-scale" -> R.drawable.ic_contact_balance_scale
    "tools" -> R.drawable.ic_contact_tools
    "rocket" -> R.drawable.ic_contact_rocket
    "lock" -> R.drawable.ic_contact_lock
    "skull-crossbones" -> R.drawable.ic_contact_skull_crossbones
    "medkit" -> R.drawable.ic_contact_medkit
    "beer" -> R.drawable.ic_contact_beer
    "coffee" -> R.drawable.ic_contact_coffee
    "flask" -> R.drawable.ic_contact_flask
    else -> null
}
