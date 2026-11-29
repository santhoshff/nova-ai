package com.nova.agent

/**
 * Safety rules, an original Kotlin take on the safe / ask / block idea from Jarvis.
 * - Risky buttons (delete, pay, send, sign out...) need the user's yes first.
 * - Apps that handle money or passwords are hands-off: Nova will not read or operate them.
 */
object Safety {
    private val RISKY = Regex(
        "(?<![\\p{L}])(delete|remove|erase|destroy|wipe|reset|deactivate|close (my |your )?account|" +
            "cancel (my |your |the )?(subscription|plan|membership|account|order)|unsubscribe|pay|purchase|buy|" +
            "place (the |your )?order|checkout|check out|confirm (payment|order|purchase|transfer)|send|transfer|" +
            "withdraw|uninstall|empty trash|discard|sign out|log out|logout|format|revoke|publish|factory reset|clear data|" +
            "eliminar|borrar|pagar|comprar|enviar|supprimer|effacer|payer|acheter|envoyer|l[oö]schen|bezahlen|kaufen|senden|" +
            "हटाएं|हटाओ|भेजें|भुगतान|खरीदें|நீக்கு|அனுப்பு|செலுத்து|வாங்கு)(?![\\p{L}])|" +
            "删除|支付|购买|发送|退出登录|削除|支払|購入|送信|삭제|결제|구매|전송",
        RegexOption.IGNORE_CASE
    )

    private val HANDS_OFF_PACKAGES = setOf(
        "com.google.android.apps.walletnfcrel", "com.google.android.apps.nbu.paisa.user", "com.phonepe.app",
        "net.one97.paytm", "in.org.npci.upiapp", "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash",
        "com.x8bit.bitwarden", "com.lastpass.lpandroid", "com.onepassword.android", "com.agilebits.onepassword",
        "com.samsung.android.spay", "com.google.android.apps.authenticator2"
    )
    private val HANDS_OFF_PATTERN = Regex("bank|wallet|\\bupi\\b|\\.pay\\b|payment|passwords?|keepass", RegexOption.IGNORE_CASE)

    fun isRisky(label: String): Boolean = RISKY.containsMatchIn(label)

    fun handsOff(pkg: String?): Boolean =
        pkg != null && (pkg in HANDS_OFF_PACKAGES || HANDS_OFF_PATTERN.containsMatchIn(pkg))
}
