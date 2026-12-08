// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam

import org.json.JSONArray
import org.json.JSONObject

data class ClientSettings(
    val useRelays: Boolean = false,
    val carriers: List<String> = emptyList(),
    val pin: String = "",
    val dns: String = "1.1.1.1:53",
    val dnsPreset: String = "cloudflare",
    val doh: Boolean = false,
    val shaping: Boolean = true,
    val fragment: Boolean = false,
    val directDomains: List<String> = emptyList(),
    val directCidrs: List<String> = emptyList(),
)

/** Soft/hard update verdict from Mobile.update(). */
data class UpdateInfo(
    val required: Boolean = false,
    val available: Boolean = false,
    val url: String = "",
    val latest: String = "",
)

data class AccountInfo(
    val name: String = "",
    val packageName: String = "",
    val quotaLimit: Long = 0,
    val quotaRemaining: Long = 0,
    val quotaReset: String = "",
    val expires: Long = 0,
    val maxDevices: Int = 0,
    val devicesUsed: Int = 0,
    val mbps: Int = 0,
    val disabled: Boolean = false,
)

data class RelayInfo(
    val id: String,
    val name: String,
    val country: String = "",
    val tier: String = "",
    val health: String = "offline",
    val invite: String = "",
    val isPublic: Boolean = false,
    val optedIn: Boolean = false,
)

/** Open catalog: system relays and donated public ones. */
fun List<RelayInfo>.catalogRelays(): List<RelayInfo> = filter { it.tier == "system" || it.isPublic }

/** Relays the user opted into that are not in the open catalog. */
fun List<RelayInfo>.privateRelays(): List<RelayInfo> = filter { it.optedIn && !it.isPublic && it.tier != "system" }

data class AdInfo(
    val id: String,
    val issuer: String,
    val relayId: String = "",
    val format: String = "card",
    val title: String = "",
    val desc: String = "",
    val link: String = "",
    val imageUrl: String = "",
    val iconUrl: String = "",
)

data class ServerProbe(
    val id: String,
    val name: String,
    val carrier: String,
    val country: String = "",
    val latencyMs: Int = 0,
    val error: String = "",
    val full: Boolean = false,
    val cooldownMs: Int = 0,
) {
    val label: String get() = if (carrier.isNotEmpty()) "$name($carrier)" else name
}

val SELECTABLE_CARRIERS = listOf("h3", "h2", "cdnws", "webtunnel", "snowflake")

val DNS_PRESETS = listOf("cloudflare", "google", "quad9", "custom")

fun parseSettings(json: String): ClientSettings {
    val o = JSONObject(json)
    return ClientSettings(
        useRelays = o.optBoolean("useRelays", false),
        carriers = o.optJSONArray("carriers")?.toStringList().orEmpty(),
        pin = o.optString("pin"),
        dns = o.optString("dns", "1.1.1.1:53"),
        dnsPreset = o.optString("dnsPreset", "cloudflare").ifEmpty { "cloudflare" },
        doh = o.optBoolean("doh", false),
        shaping = o.optBoolean("shaping", true),
        fragment = o.optBoolean("fragment", false),
        directDomains = o.optJSONArray("directDomains")?.toStringList().orEmpty(),
        directCidrs = o.optJSONArray("directCidrs")?.toStringList().orEmpty(),
    )
}

fun settingsPatch(
    useRelays: Boolean? = null,
    carriers: List<String>? = null,
    pin: String? = null,
    dnsPreset: String? = null,
    dns: String? = null,
    doh: Boolean? = null,
    shaping: Boolean? = null,
    fragment: Boolean? = null,
    directDomains: List<String>? = null,
    directCidrs: List<String>? = null,
): String {
    val o = JSONObject()
    if (useRelays != null) o.put("useRelays", useRelays)
    if (carriers != null) o.put("carriers", JSONArray(carriers))
    if (pin != null) o.put("pin", pin)
    if (dnsPreset != null) o.put("dnsPreset", dnsPreset)
    if (dns != null) o.put("dns", dns)
    if (doh != null) o.put("doh", doh)
    if (shaping != null) o.put("shaping", shaping)
    if (fragment != null) o.put("fragment", fragment)
    if (directDomains != null) o.put("directDomains", JSONArray(directDomains))
    if (directCidrs != null) o.put("directCidrs", JSONArray(directCidrs))
    return o.toString()
}

fun parseUpdate(json: String): UpdateInfo {
    val trimmed = json.trim()
    if (trimmed.isEmpty() || trimmed == "{}" || trimmed == "null") return UpdateInfo()
    val o = runCatching { JSONObject(trimmed) }.getOrNull() ?: return UpdateInfo()
    return UpdateInfo(
        required = o.optBoolean("required"),
        available = o.optBoolean("available"),
        url = o.optString("url"),
        latest = o.optString("latest"),
    )
}

fun parseAccount(json: String): AccountInfo {
    val trimmed = json.trim()
    if (trimmed.isEmpty() || trimmed == "{}" || trimmed == "null") return AccountInfo()
    val o = JSONObject(trimmed)
    return AccountInfo(
        name = o.optString("name"),
        packageName = o.optString("package"),
        quotaLimit = o.optLong("quotaLimit"),
        quotaRemaining = o.optLong("quotaRemaining"),
        quotaReset = o.optString("quotaReset"),
        expires = o.optLong("expires"),
        maxDevices = o.optInt("maxDevices"),
        devicesUsed = o.optInt("devicesUsed"),
        mbps = o.optInt("mbps"),
        disabled = o.optBoolean("disabled"),
    )
}

/** True when control returned usable subscription fields (name alone is enough). */
fun accountHasDetails(a: AccountInfo): Boolean =
    a.name.isNotBlank() || a.packageName.isNotBlank() || a.quotaLimit > 0 || a.maxDevices > 0 || a.expires > 0

fun parseRelays(json: String): List<RelayInfo> {
    val arr = JSONArray(json)
    return buildList {
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            add(
                RelayInfo(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    country = o.optString("country"),
                    tier = o.optString("tier"),
                    health = o.optString("health", "offline"),
                    invite = o.optString("invite"),
                    isPublic = o.optBoolean("public", false),
                    optedIn = o.optBoolean("optedIn", false),
                ),
            )
        }
    }
}

fun parseAds(json: String): List<AdInfo> {
    val trimmed = json.trim()
    if (trimmed.isEmpty() || trimmed == "null") return emptyList()
    val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(
                AdInfo(
                    id = o.optString("id"),
                    issuer = o.optString("issuer"),
                    relayId = o.optString("relayId").ifEmpty { o.optString("relay_id") },
                    format = o.optString("format", "card"),
                    title = o.optString("title"),
                    desc = o.optString("desc").ifEmpty { o.optString("description") },
                    link = o.optString("link"),
                    imageUrl = o.optString("imageUrl").ifEmpty { o.optString("image_url") },
                    iconUrl = o.optString("iconUrl").ifEmpty { o.optString("icon_url") },
                ),
            )
        }
    }
}

fun parseProbes(json: String): List<ServerProbe> {
    val trimmed = json.trim()
    if (trimmed.isEmpty() || trimmed == "null") return emptyList()
    val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(
                ServerProbe(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    carrier = o.optString("carrier"),
                    country = o.optString("country"),
                    latencyMs = o.optInt("latencyMs"),
                    error = o.optString("error"),
                    full = o.optBoolean("full"),
                    cooldownMs = o.optInt("cooldownMs"),
                ),
            )
        }
    }
}

/** Empty stored list means “all on”; materialize so the UI never shows empty=auto. */
private fun effectiveCarriers(carriers: List<String>): List<String> =
    if (carriers.isEmpty()) SELECTABLE_CARRIERS else SELECTABLE_CARRIERS.filter { it in carriers }

fun carrierEnabled(carriers: List<String>, kind: String): Boolean =
    kind in effectiveCarriers(carriers)

/**
 * Toggle a protocol chip. Empty storage is treated as all-on; the result is always an
 * explicit non-empty list so the last chip cannot be cleared.
 */
fun toggleCarrier(carriers: List<String>, kind: String): List<String> {
    val cur = effectiveCarriers(carriers).toMutableSet()
    if (kind in cur) {
        if (cur.size <= 1) return effectiveCarriers(carriers)
        cur.remove(kind)
    } else {
        cur.add(kind)
    }
    return SELECTABLE_CARRIERS.filter { it in cur }
}

/** True when [link] is safe to open from an ad (http/https only). */
fun isSafeAdLink(link: String): Boolean {
    val u = link.trim().lowercase()
    return u.startsWith("https://") || u.startsWith("http://")
}

private enum class ByteUnit(val div: Double) {
    B(1.0), KB(1024.0), MB(1024.0 * 1024), GB(1024.0 * 1024 * 1024), TB(1024.0 * 1024 * 1024 * 1024),
}

private fun pickByteUnit(n: Long): ByteUnit = when {
    n < 1024 -> ByteUnit.B
    n < 1024L * 1024 -> ByteUnit.KB
    n < 1024L * 1024 * 1024 -> ByteUnit.MB
    n < 1024L * 1024 * 1024 * 1024 -> ByteUnit.GB
    else -> ByteUnit.TB
}

private fun ByteUnit.label(persian: Boolean): String = when (this) {
    ByteUnit.B -> if (persian) "بایت" else "B"
    ByteUnit.KB -> if (persian) "کیلوبایت" else "KB"
    ByteUnit.MB -> if (persian) "مگابایت" else "MB"
    ByteUnit.GB -> if (persian) "گیگابایت" else "GB"
    ByteUnit.TB -> if (persian) "ترابایت" else "TB"
}

private fun byteNumberFormat(persian: Boolean) = java.text.NumberFormat.getNumberInstance(
    if (persian) java.util.Locale.forLanguageTag("fa") else java.util.Locale.US,
).apply {
    maximumFractionDigits = 1
    minimumFractionDigits = 0
}

/** Amount with a unit chosen for [n], e.g. "18.8 GB". */
fun formatByteAmount(n: Long, persian: Boolean = false): String {
    val unit = pickByteUnit(n.coerceAtLeast(0))
    val nf = byteNumberFormat(persian)
    return "${nf.format(n.coerceAtLeast(0) / unit.div)} ${unit.label(persian)}"
}

/** Two amounts with one shared unit, e.g. "1.2 / 20 GB". */
fun formatQuotaPair(usedOrRemaining: Long, limit: Long, persian: Boolean = false): String {
    val unit = pickByteUnit(maxOf(usedOrRemaining, limit).coerceAtLeast(0))
    val nf = byteNumberFormat(persian)
    val a = usedOrRemaining.coerceAtLeast(0) / unit.div
    val l = limit.coerceAtLeast(0) / unit.div
    return "${nf.format(a)} / ${nf.format(l)} ${unit.label(persian)}"
}

/** Fraction of quota consumed (0..1). */
fun quotaUsedFraction(remaining: Long, limit: Long): Float {
    if (limit <= 0) return 0f
    val used = (limit - remaining).coerceIn(0, limit)
    return used.toFloat() / limit.toFloat()
}

/** Map raw tunnel/control errors to a short user-facing string resource. */
fun friendlyFailureRes(reason: String?): Int {
    val r = reason.orEmpty().lowercase()
    return when {
        "timeout" in r || "deadline exceeded" in r || "timed out" in r -> R.string.failed_timeout
        "ctrl.dotvpn" in r || "control" in r && ("unreachable" in r || "failed to connect" in r || "connection refused" in r) ->
            R.string.failed_control
        "network" in r || "unreachable" in r || "no route" in r -> R.string.failed_network
        else -> R.string.failed_generic
    }
}

fun isFreePlan(packageName: String): Boolean {
    val p = packageName.trim().lowercase()
    return p.isEmpty() || p == "free" || p == "basic"
}

fun daysUntil(unixSec: Long, nowSec: Long = System.currentTimeMillis() / 1000): Int? {
    if (unixSec <= 0) return null
    val d = ((unixSec - nowSec) / 86400).toInt()
    return d
}

private fun JSONArray.toStringList(): List<String> =
    buildList { for (i in 0 until length()) add(optString(i)) }
