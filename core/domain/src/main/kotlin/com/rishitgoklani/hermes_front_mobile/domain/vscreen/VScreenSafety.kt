package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.eval.PaymentGuard
import com.rishitgoklani.hermes_front_mobile.domain.safety.KillSwitch
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiTree

/** The kill switch stops the agent's screen like every other phone action. */
class KillSwitchGate(private val kill: KillSwitch) : AgentGate {
    override suspend fun refusal(): String? = if (kill.isActive()) "Kill switch active: reset it on the phone." else null
}

/** Closes the virtual screen the moment the kill switch is triggered. Runs until cancelled. */
class CloseOnKillSwitch(private val session: VirtualScreenSession, private val kill: KillSwitch) {
    suspend fun run(): Nothing = kill.active.collect { active -> if (active) session.shutdown() }
}

/** Apps the agent never opens or works in: money, the phone's own security, shells (they would step around every rule here) and this app. */
class VScreenAppPolicy(private val ownPackage: String) {
    fun refusal(packageName: String, label: String = packageName): String? {
        val p = packageName.lowercase()
        return when {
            p.isEmpty() -> null
            p in PAYMENT || PAYMENT_WORDS.containsMatchIn(p) -> "$label handles money, so it stays on your own screen. I will not work in it."
            p == ownPackage.lowercase() -> "I cannot open myself on my own screen."
            p in PROTECTED || PROTECTED_WORDS.containsMatchIn(p) -> "$label guards this phone, so I will not work in it."
            else -> null
        }
    }

    private companion object {
        val PAYMENT = setOf(
            "com.google.android.apps.nbu.paisa.user", "com.google.android.apps.walletnfcrel", "com.phonepe.app", "net.one97.paytm", "in.org.npci.upiapp",
            "com.dreamplug.androidapp", "com.paypal.android.p2pmobile", "com.mipay.wallet.in", "com.mipay.in.wallet", "com.samsung.android.spay",
            "com.venmo", "com.squareup.cash", "com.sbi.lotusintouch", "com.sbi.upi", "com.csam.icici.bank.imobile", "com.snapwork.hdfc", "com.axis.mobile", "com.msf.kbank.mobile",
        )
        val PAYMENT_WORDS = Regex("""bank|\.upi|upi\.|paisa|wallet""")
        val PROTECTED = setOf(
            "me.weishu.kernelsu", "com.rifsxd.ksunext", "com.topjohnwu.magisk", "me.bmax.apatch", "com.termux", "bin.mt.plus", "bin.mt.plus.canary",
            "moe.shizuku.privileged.api", "com.android.shell", "com.android.packageinstaller", "com.google.android.packageinstaller",
            "com.miui.packageinstaller", "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.lbe.security.miui",
        )
        val PROTECTED_WORDS = Regex("""terminal|kernelsu|magisk|authenticator|passwordmanager|bitwarden|keepass|lastpass|1password""")
    }
}

/**
 * Payment hard stop on the virtual screen. A payment-looking target is never touched on the first request, whatever `confirm` says: the
 * request is held, and only a second identical one with `confirm=true`, at least [minAnswerMs] later (time to hear the question and say
 * yes) and within [ttlMs], goes through. One yes covers one tap.
 */
class PaymentHold(private val clock: () -> Long = System::currentTimeMillis, private val minAnswerMs: Long = 4_000, private val ttlMs: Long = 2 * 60_000L) {
    private val held = HashMap<String, Long>()

    fun allows(key: String, confirmed: Boolean): Boolean = synchronized(held) {
        val now = clock()
        held.values.removeAll { now - it > ttlMs }
        val since = held[key]
        if (confirmed && since != null && now - since >= minAnswerMs) { held.remove(key); true }
        else { if (since == null) held[key] = now; false }
    }

    fun clear() = synchronized(held) { held.clear() }
}

/** Everything that is checked before the agent touches the virtual screen. */
class VScreenSafety(val apps: VScreenAppPolicy, private val payments: PaymentHold = PaymentHold()) {
    /** Why an app may not be opened. */
    fun openRefusal(app: AppTarget): String? = apps.refusal(app.packageName, app.label)

    /** Why the agent may not even read this screen: an app it never works in came up on it. */
    fun readRefusal(screen: UiNode?): String? =
        screen?.let { root -> UiTree.flatten(root).map { it.pkg }.distinct().firstNotNullOfOrNull { apps.refusal(it, "The app that came up") } }

    /** Why [planned] may not be performed, as the result to answer with, or null to go ahead. Going back is always allowed. */
    fun actionRefusal(planned: PlannedAction, confirmed: Boolean): ActionResult? {
        val action = planned.action
        if (action is VAction.Press && action.key == VKey.Back) return null
        val screen = planned.screen
        readRefusal(screen)?.let { return VirtualScreenSession.denied(it) }
        if (screen == null || UiTree.flatten(screen).none { it.label.isNotEmpty() }) return VirtualScreenSession.denied(BLIND)
        if (VScreenPayment.asksForASecret(screen)) return VirtualScreenSession.denied(SECRET)
        if (action is VAction.Type && planned.element?.password == true) return VirtualScreenSession.denied(SECRET)
        val hit = VScreenPayment.hit(planned) ?: return null
        val key = "$hit\n${planned.element?.label.orEmpty()}\n${screen.pkg}"
        return if (payments.allows(key, confirmed)) null else VirtualScreenSession.denied("Payment stop: \"$hit\" would spend money, so I did not touch it. ${PaymentGuard.CONFIRM_NEEDED}")
    }

    /** The screen changed hands: an earlier question about paying no longer counts. */
    fun forget() = payments.clear()

    companion object {
        const val SECRET = "This screen asks for a PIN, password or one-time code. Those are yours alone: take over the virtual screen and enter it yourself."
        const val BLIND = "I cannot read what is on that screen, so I will not touch it blind. Take over the virtual screen if you want to continue."
    }
}

/** Finds money and secrets under a planned action. */
object VScreenPayment {
    private val secretScreen = Regex(
        """\bupi\s*pin\b|\benter\s+(your\s+|the\s+)?(\d[- ]digit\s+)?(m?pin|otp|cvv|verification\s+code)\b|\bone[- ]time\s+(password|passcode|pin)\b|\bcvv\b|पिन\s*(डालें|दर्ज)""",
        RegexOption.IGNORE_CASE,
    )
    private val secretField = Regex("""\b(upi\s*pin|m?pin|otp|cvv|password|passcode)\b|पिन""", RegexOption.IGNORE_CASE)

    fun asksForASecret(screen: UiNode): Boolean = UiTree.flatten(screen).any { n ->
        secretScreen.containsMatchIn(n.label) || (n.focused && n.editable && (n.password || secretField.containsMatchIn("${n.label} ${n.id.replace('_', ' ')}")))
    }

    /** The payment wording [planned] would act on, or null. */
    fun hit(planned: PlannedAction): String? = when (val a = planned.action) {
        is VAction.Tap -> first(labelsAround(planned.screen, planned.x, planned.y) + own(planned.element) + query(a.target))
        is VAction.Swipe -> first(labelsAround(planned.screen, a.x1, a.y1) + labelsAround(planned.screen, a.x2, a.y2))
        is VAction.Type -> PaymentGuard.match(a.value) ?: if ('\n' in a.value) onScreen(planned.screen) else null
        // Enter presses whatever has focus, and often the screen's main button: any payment wording on the screen counts.
        is VAction.Press -> if (a.key == VKey.Enter) onScreen(planned.screen) else null
    }

    private fun first(texts: List<String>) = texts.firstNotNullOfOrNull { PaymentGuard.match(it) }
    private fun own(n: UiNode?) = listOfNotNull(n?.text, n?.desc, n?.id?.substringAfter(":id/")?.replace('_', ' '))
    private fun query(t: VTarget) = if (t is VTarget.Element) listOfNotNull(t.query.text, t.query.desc, t.query.id) else emptyList()
    private fun onScreen(screen: UiNode?) = first(screen?.let { UiTree.flatten(it).map { n -> n.label } }.orEmpty())

    private fun area(n: UiNode) = (n.right - n.left).toLong() * (n.bottom - n.top)
    private fun holds(n: UiNode, x: Int, y: Int) = x in n.left..n.right && y in n.top..n.bottom

    /**
     * What a finger at (x, y) touches: the smallest labelled element there, and everything written on the smallest clickable element there
     * (a button whose "Pay" is a child text, tapped beside the word). A clickable area covering half the screen is not a button.
     */
    fun labelsAround(screen: UiNode?, x: Int, y: Int): List<String> {
        screen ?: return emptyList()
        val button = UiTree.flatten(screen).filter { it.clickable && holds(it, x, y) && area(it) * 2 < area(screen) }.minByOrNull(::area)
        return own(PaymentGuard.nodeAt(screen, x, y)) + button?.let { b -> UiTree.flatten(b).flatMap(::own) }.orEmpty()
    }
}
