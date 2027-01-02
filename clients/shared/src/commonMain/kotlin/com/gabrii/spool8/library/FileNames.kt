package com.gabrii.spool8.library

/** What it's called outside of the app: the name that people gave it, which stays as it is in here. */
fun LibraryEntry.fileName(): String {
    val ending = if (what.kind == EntryKind.FULL_BACKUP) ".bin" else ".loom8"
    return safeFileName(what.name.trim().removeSuffix(ending) + ending)
}

/** [name] as every system takes it, Windows too. */
internal fun safeFileName(name: String): String {
    val ending = name.substringAfterLast('.', "").let { if (it.isEmpty() || it.length > LONGEST_ENDING) "" else ".$it" }
    val stem = name.removeSuffix(ending)
        .map { if (it < ' ' || it == '\u007F' || it in "/\\:*?\"<>|") '-' else it }.joinToString("")
        .trim { it == ' ' || it == '.' }
    // (not through the middle of an emoji)
    val short = if (stem.length <= LONGEST) stem else stem.take(LONGEST).dropLastWhile { it.isHighSurrogate() }.trimEnd()
    return short.ifEmpty { "SPOOL-8" } + ending
}

private const val LONGEST = 60
private const val LONGEST_ENDING = 8
