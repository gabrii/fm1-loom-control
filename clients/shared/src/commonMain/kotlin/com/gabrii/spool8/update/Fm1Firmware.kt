package com.gabrii.spool8.update

import com.gabrii.spool8.mirror.MirrorEdition

/** What an FM-1 runs, as far as it says so. */
data class Fm1Firmware(
    val maker: FirmwareMaker,
    /** As it calls itself: "SPOOL-8", "LOOM-8", "Felucca"... or what its makers' version says. */
    val name: String,
    /** "0.48", or null when it doesn't say. */
    val version: String? = null,
    /** Of SPOOL-8 only, and only one that tells it (from 0.48). */
    val build: Int? = null,
    val interfaceNumber: Int? = null,
    val edition: MirrorEdition? = null,
    /** The package it came from, as it answers an installer: "FM-1_10004800". Null over Bluetooth, where nothing does. */
    val identity: String? = null,
    /** An update was cut off: [maker]'s update loader waits for the rest of it, and nothing else runs until it's finished. */
    val isUpdating: Boolean = false,
    /** M-VAVE's Open firmware, which takes only M-VAVE's own in its place. */
    val isOpen: Boolean = false,
)

enum class FirmwareMaker {
    SPOOL8,

    /** LOOM-8, or another firmware on fm1-base: what it keeps may be saved with its own backup. */
    FM1_BASE,

    /** The FM-1's own, as it's sold. */
    MVAVE,
    OTHER,
}
