package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.link.u8

// What a firmware is called, from the texts in its app: after M-Flasher's web/lib/firmware.js (MIT, Copyright (c) 2026 Julius
// Vitkauskas: files/M-Flasher-MIT.txt), which shares its cases with M-Flasher itself. The texts on its screens are only for its
// name; what it says to an installer ("FM-1_918") says whose it is.

/** [identity] is what it says to an installer, when it's in there. */
internal class FirmwareLabel(val name: String, val version: String?, val identity: String?, val isStock: Boolean = false)

private val MODELS = listOf("FM-1", "MiniFM", "SMK-37 Pro", "SMK-37 Elite")

/** Where M-VAVE's firmwares save: one that says it's theirs but saves elsewhere is somebody's own. */
private val STOCK_SAVES_AT = mapOf(
    "FM-1_009" to 0x94000L,
    "FM-1_014" to 0x94000L,
    "FM-1_015" to 0x93000L,
    "FM-1_016" to 0xBA000L,
    "MiniFM_016" to 0xBA000L,
    "SMK-37 Pro_016" to 0x9D000L,
    "SMK-37 Elite_016" to 0x9D000L,
)

private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9 ._+-]{1,31}")
private val VERSION = Regex("[vV]?\\d{1,5}(?:\\.\\d{1,5}){1,3}")
private val VARIANT = Regex("[A-Za-z0-9_]{1,16}")
private val UNIT = Regex("(?:MS|S|HZ|KHZ|DB)", RegexOption.IGNORE_CASE)
private val COMMON_WORD = Regex("(?:USB|MIDI|BLE|LUA|REV|CYM|CYMBAL|RIDE|SPLASH|CRASH)", RegexOption.IGNORE_CASE)
private val ENDS_IN_NUMBER = Regex(".* \\d+")
private val IDENTITY = Regex("((?:FM-1|MiniFM|SMK-37|MKE-P37)(?:[ +].*)?)_(\\d+)")
private val RELEASE = Regex("_\\d+")

private fun isName(text: String) = NAME.matches(text) && !text.endsWith(" ")

private fun isPlausible(text: String) =
    isName(text) && text.any { it in 'a'..'z' || it in 'A'..'Z' } && !COMMON_WORD.matches(text)

/** After its first space. */
private fun tailOf(text: String): String? = text.substringAfter(' ', "").takeIf { ' ' in text }

/** "SLOOP 2.8.5" in two, and "INFEKT ELITE 1.0.4 USB", which names its variant. */
private fun bannerIn(text: String): Pair<String, String>? {
    val space = text.lastIndexOf(' ')
    if (space < 0) return null
    val last = text.substring(space + 1)
    if (VERSION.matches(last) || last == "DEV") return text.substring(0, space) to last
    if (UNIT.matches(last)) return null
    val before = if (space == 0) -1 else text.lastIndexOf(' ', space - 1)
    if (before < 0 || !VERSION.matches(text.substring(before + 1, space)) || !VARIANT.matches(last)) return null
    return text.substring(0, before) to text.substring(before + 1)
}

private class Code(val id: String, val product: String, val number: String)

private fun codeOf(text: String): Code? =
    IDENTITY.matchEntire(text)?.destructured?.let { (product, number) -> Code(text, product, number) }?.takeIf { isName(it.product) }

/** The later release last; 000 is none. */
private val BY_RELEASE = compareBy<Code>({ it.number != NO_RELEASE }, { it.number.length }, { it.number }, { it.product })
private const val NO_RELEASE = "000"

/** [app] is the firmware's app.bin in the clear, [savesAt] where its "VM" area is. Null when nothing in it says what it is. */
internal fun firmwareLabel(app: ByteArray, savesAt: Long?): FirmwareLabel? {
    // Its texts, each up to a zero, and the longer runs of letters, where several may be packed together
    val words = LinkedHashSet<String>()
    val packed = ArrayList<String>()
    var namesALoader = false
    var start = 0
    for (i in 0..app.size) {
        if (i < app.size && app.u8(i) in 32..126) continue
        val size = i - start
        val isWord = i < app.size && app[i].toInt() == 0 && size in 2..96
        if (isWord || size >= 4) {
            val text = app.decodeToString(start, i)
            if (isWord) words.add(text)
            if (size >= 8) packed.add(text)
            namesALoader = namesALoader || "ota-" in text
        }
        start = i + 1
    }

    var codes = words.mapNotNull(::codeOf)
    val isAlone = codes.size == 1
    if (codes.isEmpty()) codes = words.filter { "ota-" !in it }.mapNotNull(::tailOf).mapNotNull(::codeOf)
    val products = ProductCodes(codes, packed)
    val own = codes.maxWithOrNull(BY_RELEASE)
    val best = own?.takeIf { it.number != NO_RELEASE } ?: products.known.maxWithOrNull(BY_RELEASE) ?: own

    val (names, areSure) = namesIn(words, best?.product)
    val isStock = isAlone && products.haveOneRelease && own != null && STOCK_SAVES_AT[own.id].let { it != null && it == savesAt }
    return when {
        names.size == 1 && (areSure || !isStock) -> names.single().let { FirmwareLabel(it, versionOf(words, it), best?.id) }
        names.isEmpty() && isStock && !namesALoader -> FirmwareLabel(best!!.product, best.number, best.id, isStock = true)
        else -> best?.let { FirmwareLabel(it.id, null, it.id) }
    }
}

/** The releases it names, by product: the latest of each. */
private class ProductCodes(codes: List<Code>, packed: List<String>) {
    private val latest = LinkedHashMap<String, Code>()
    private var isOneEach = true

    init {
        codes.filter { it.product in MODELS }.forEach(::add)
        for (text in packed.flatMap(::withoutLoaders)) {
            for (product in MODELS) {
                val prefix = product + "_"
                var at = text.indexOf(prefix)
                while (at >= 0) {
                    val digits = text.substring(at + prefix.length).takeWhile { it in '0'..'9' }
                    if (digits.length >= 3 && prefix.length + digits.length <= 96) add(Code(prefix + digits, product, digits))
                    at = text.indexOf(prefix, at + prefix.length)
                }
            }
        }
    }

    val known: List<Code> = latest.values.filter { it.number != NO_RELEASE }.ifEmpty { latest.values.toList() }
    val haveOneRelease: Boolean = isOneEach && latest.size == 1

    private fun add(code: Code) {
        val old = latest[code.product]
        if (old != null && old.id != code.id) isOneEach = false
        if (old == null || BY_RELEASE.compare(code, old) > 0) latest[code.product] = code
    }

    /** An update loader's name ("ota-FM-1_015") is left out up to its release's end: it isn't the firmware's. */
    private fun withoutLoaders(text: String): List<String> {
        val parts = text.split("ota-")
        return parts.take(1) + parts.drop(1).mapNotNull { part -> RELEASE.find(part)?.let { part.substring(it.range.last + 1) } }
    }
}

/**
 * What it may be called, and whether that's sure: by what it says as it starts, then by its rescue over USB, then by its crash
 * screen. Whoever builds on another's firmware often leaves the other's name in it.
 */
private fun namesIn(words: Set<String>, product: String?): Pair<Set<String>, Boolean> {
    val banners = words.mapNotNull { bannerIn(it)?.first }.toSet()
    val titles = banners + banners.mapNotNull(::tailOf)
    for (suffix in listOf(" SAFE MODE", " USB RESCUE", " CRASH")) {
        val names = words.filter { it.endsWith(suffix) }.map { it.removeSuffix(suffix) }.filter { name ->
            isName(name) && when (suffix) {
                " SAFE MODE" -> "STARTING $name..." in words
                " USB RESCUE" -> name in titles || "$name CRASH" in words
                else -> name in words && isPlausible(name) && !ENDS_IN_NUMBER.matches(name)
            }
        }.toSet()
        if (names.isNotEmpty()) return names to (suffix != " CRASH")
    }
    val inModel = product?.let(::tailOf)
    return banners.filter { isPlausible(it) && (it in words || inModel == it) }.toSet() to false
}

private fun versionOf(words: Set<String>, name: String): String? {
    val hasRescue = "$name USB RESCUE" in words
    val isFork = hasRescue && "$name CRASH" in words
    val tails = if (isFork) words.mapNotNull(::tailOf).toSet() else emptySet()
    val versions = LinkedHashSet<String>()
    for (text in words) {
        bannerIn(text)?.let { (of, version) -> if (of == name || (hasRescue && tailOf(of) == name)) versions.add(version) }
        // "2.6.1 (BASE 2.6)": its own, and what it's built on
        val at = text.indexOf(" (")
        if (isFork && at > 0 && text.endsWith(")") && VERSION.matches(text.substring(0, at))) {
            val base = text.substring(at + 2, text.length - 1)
            if (bannerIn(base) != null && base in tails) versions.add(text.substring(0, at))
        }
    }
    if (versions.size > 1) {
        versions.remove("DEV")
        versions.filter { ' ' in it }.forEach { versions.remove(it.substringBefore(' ')) }
    }
    return versions.singleOrNull()
}
