package com.nova.agent

/**
 * Safety rules (original Kotlin take on the safe / ask / block idea):
 * - Risky buttons (delete, pay, send, sign out...) need the user's tap on an on-screen Allow prompt.
 * - Apps that handle money, passwords, permissions or installs are hands-off: Nova will not read or operate them.
 * - Sensitive-looking text (card numbers, OTPs, PINs) is masked before anything is sent to Gemini.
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
        // money
        "com.google.android.apps.walletnfcrel", "com.google.android.apps.nbu.paisa.user", "com.phonepe.app",
        "net.one97.paytm", "in.org.npci.upiapp", "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash",
        "com.samsung.android.spay",
        // passwords / 2FA
        "com.x8bit.bitwarden", "com.lastpass.lpandroid", "com.onepassword.android", "com.agilebits.onepassword",
        "com.google.android.apps.authenticator2",
        // permission / install / security controls: a prompt-injection must not be able to widen Nova's own access
        "com.android.settings", "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.miui.securitycenter", "com.miui.packageinstaller", "com.android.vending"
    )
    private val HANDS_OFF_PATTERN = Regex("bank|wallet|\\bupi\\b|\\.pay\\b|payment|passwords?|keepass", RegexOption.IGNORE_CASE)

    private val LONG_NUMBER = Regex("(?<![\\d+])(?:\\d[ -]?){12,19}(?!\\d)")
    private val CODE_AFTER_WORD = Regex(
        "(?i)\\b(otp|pin|cvv|cvc|password|passcode|verification code|code)\\b([^\\d]{0,15})(\\d{3,8})"
    )

    fun isRisky(label: String): Boolean = RISKY.containsMatchIn(label)

    fun handsOff(pkg: String?): Boolean =
        pkg != null && (pkg in HANDS_OFF_PACKAGES || HANDS_OFF_PATTERN.containsMatchIn(pkg))

    /** Masks card-like numbers and codes that follow words like OTP / PIN / password. */
    fun redact(s: String): String =
        s.replace(CODE_AFTER_WORD) { m -> "${m.groupValues[1]}${m.groupValues[2]}[hidden]" }
            .replace(LONG_NUMBER, "[number hidden]")
}
