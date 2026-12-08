// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam

private val invitePattern = Regex("""dv://[A-Za-z0-9_-]+""")
private val relayPattern = Regex("""dvr://[A-Za-z0-9_-]+""")

/** Collapse soft line-wraps so mid-token breaks still match; keep spaces as delimiters. */
fun stripInviteNoise(text: String?): String? =
    text?.replace(Regex("""[\n\r]+"""), "")?.takeIf { it.isNotEmpty() }

/** First dv:// invite in [text] (clipboard, QR payload, intent data), or null. */
fun findInvite(text: String?): String? =
    text?.let { invitePattern.find(stripInviteNoise(it).orEmpty())?.value }

/** First dvr:// URI in [text], or null. */
fun findRelayInvite(text: String?): String? =
    text?.let { relayPattern.find(stripInviteNoise(it).orEmpty())?.value }

/** True when [uri] is a dv:// account invite. */
fun isAccountInvite(uri: String?): Boolean = findInvite(uri) != null

/** True when [uri] is a dvr:// relay invite. */
fun isRelayInvite(uri: String?): Boolean = findRelayInvite(uri) != null

/** How a scanned or pasted payload should be routed. */
sealed class InvitePayload {
    data class Account(val uri: String) : InvitePayload()
    data class Relay(val uri: String) : InvitePayload()
    data object Unrecognized : InvitePayload()
}

/** Classify a QR/clipboard/deep-link string as account, relay, or neither. Account wins if both match. */
fun classifyInvitePayload(raw: String?): InvitePayload {
    val invite = findInvite(raw)
    if (invite != null) return InvitePayload.Account(invite)
    val relay = findRelayInvite(raw)
    if (relay != null) return InvitePayload.Relay(relay)
    return InvitePayload.Unrecognized
}

/**
 * Deep-link policy C: auto-apply when empty; confirm replace when already
 * configured. Relays confirm when an account is already present.
 */
enum class DeepLinkAction { AutoApply, ConfirmReplace, ConfirmRelay, Ignore }

fun deepLinkAction(uri: String?, configured: Boolean): DeepLinkAction {
    return when (classifyInvitePayload(uri)) {
        is InvitePayload.Account -> if (configured) DeepLinkAction.ConfirmReplace else DeepLinkAction.AutoApply
        is InvitePayload.Relay -> if (configured) DeepLinkAction.ConfirmRelay else DeepLinkAction.AutoApply
        InvitePayload.Unrecognized -> DeepLinkAction.Ignore
    }
}
