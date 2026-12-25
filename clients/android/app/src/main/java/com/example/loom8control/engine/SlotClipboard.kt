package com.example.loom8control.engine

/** What a pad can stand for that can be picked, made, deleted and copied: all three follow the same rules. */
enum class SlotKind { PATTERN, BAR, SCENE }

/** One place: a track's pattern ([idx]), a bar ([idx]) of a track's pattern [pat], or a scene ([idx] alone). */
data class Slot(val kind: SlotKind, val idx: Int, val trk0: Int = 0, val pat: Int = 0)

/** [BLANK]: the one selected, with nothing in it: there to be picked, but not to be copied or deleted. */
enum class SlotFill { EMPTY, BLANK, FILLED }

enum class SlotAskKind { CREATE, DELETE, OVERWRITE }

/** A pad waiting for its second press; [from] is what an [SlotAskKind.OVERWRITE] would put there. */
data class SlotAsk(val kind: SlotAskKind, val slot: Slot, val from: Slot? = null)

/** What a press, a release or the clock came to. The engine does it (LCP) and says it; the pads are drawn from the state. */
sealed interface SlotEvent {
    data object None : SlotEvent
    data class Select(val slot: Slot) : SlotEvent
    data class Create(val slot: Slot) : SlotEvent
    data class Delete(val slot: Slot) : SlotEvent
    data class Copy(val from: Slot, val to: Slot, val overwrite: Boolean) : SlotEvent
    data class Blocked(val from: Slot, val to: Slot) : SlotEvent

    /** The copy in hand was put down: its own pad pressed again, or its time was up. */
    data object Dropped : SlotEvent
}

/**
 * The one state machine behind the pattern, bar and scene pads.
 *
 * - tap a filled slot: select it (on release); tap an empty one: green, tap again: create it
 * - hold a filled one for the delete time: red, tap again: delete it (patterns and scenes)
 * - hold one and press another: copy it there; a filled one turns orange first and is replaced on the second press
 * - hold one and go elsewhere ([leave]: another track, view or page): it is carried. The pad may be let go, and the next
 *   slot of its kind that is pressed gets it, by the same rules
 *
 * No Android, MIDI or clock in here: the caller passes the time and says what each pad stands for.
 */
class SlotClipboard {
    private class Held(val pad: Int, val slot: Slot, val downMs: Long, val copyable: Boolean) {
        var armed = false
        var used = false
    }

    private var held: Held? = null
    private var carriedMs = 0L

    /** The slot carried away from its own view, or null. */
    var carried: Slot? = null
        private set

    var ask: SlotAsk? = null
        private set

    /** The slot a copy is being made of right now (carried, or held with a copy asked for or made): its pad blinks. */
    val source: Slot?
        get() = carried ?: held?.takeIf { it.used }?.slot

    /** Whether the clock matters soon (the hold to delete is running). */
    val isTiming: Boolean
        get() = held?.let { it.copyable && !it.armed && !it.used && it.slot.kind != SlotKind.BAR } ?: false

    fun press(pad: Int, slot: Slot, fill: SlotFill, nowMs: Long, canPaste: (Slot, Slot) -> Boolean): SlotEvent {
        val asked = ask
        ask = null
        if (asked != null && asked.slot == slot) {
            return when (asked.kind) {
                SlotAskKind.CREATE -> SlotEvent.Create(slot).also { held = null }
                SlotAskKind.DELETE -> SlotEvent.Delete(slot).also { held = null }
                SlotAskKind.OVERWRITE -> copy(asked.from!!, slot, overwrite = true)
            }
        }
        if (carried == slot) {
            carried = null
            held = null
            return SlotEvent.Dropped
        }
        val h = held
        val from = when {
            // Two filled pads in quick succession are two taps, not a copy
            h != null && h.pad != pad && h.copyable && h.slot.kind == slot.kind && h.slot != slot &&
                (fill != SlotFill.FILLED || h.used || nowMs - h.downMs >= ROLL_MS) -> h.slot

            else -> carried?.takeIf { it.kind == slot.kind }
        }
        if (from != null) {
            h?.used = true
            if (!canPaste(from, slot)) return SlotEvent.Blocked(from, slot)
            if (fill != SlotFill.FILLED) return copy(from, slot, overwrite = false)
            ask = SlotAsk(SlotAskKind.OVERWRITE, slot, from)
            return SlotEvent.None
        }
        if (fill == SlotFill.EMPTY) {
            held = null
            ask = SlotAsk(SlotAskKind.CREATE, slot)
        } else {
            held = Held(pad, slot, nowMs, copyable = fill == SlotFill.FILLED)
        }
        return SlotEvent.None
    }

    private fun copy(from: Slot, to: Slot, overwrite: Boolean): SlotEvent {
        if (carried == from) carried = null
        held?.used = true
        return SlotEvent.Copy(from, to, overwrite)
    }

    fun release(pad: Int): SlotEvent {
        val h = held?.takeIf { it.pad == pad } ?: return SlotEvent.None
        held = null
        return if (h.used || h.armed) SlotEvent.None else SlotEvent.Select(h.slot)
    }

    /** True when something changed: the delete guard went red, or a copy in hand ran out of time. */
    fun tick(nowMs: Long, deleteHoldMs: Long): Boolean {
        val h = held
        if (h != null && isTiming && nowMs - h.downMs >= deleteHoldMs) {
            h.armed = true
            ask = SlotAsk(SlotAskKind.DELETE, h.slot)
            return true
        }
        if (carried != null && nowMs - carriedMs >= CARRY_MS) {
            drop()
            return true
        }
        return false
    }

    /** The pads are about to show something else: what is held goes along. */
    fun leave(nowMs: Long) {
        ask = null
        held?.let { if (it.copyable && nowMs - it.downMs >= ROLL_MS) carried = it.slot }
        held = null
        carriedMs = nowMs
    }

    /** Any other control: no question stays open and the pad held does nothing more. A copy in hand stays there. */
    fun disarm(): Boolean {
        val changed = ask != null || held != null
        ask = null
        held = null
        return changed
    }

    /** Nothing asked, held or carried. True when a copy was in hand. */
    fun drop(): Boolean {
        val had = carried != null
        disarm()
        carried = null
        return had
    }

    companion object {
        /** Under this, a pad still down when the next one goes down is fast playing, not a hold. */
        const val ROLL_MS = 180L

        /** A copy in hand is forgotten after this long without going anywhere. */
        const val CARRY_MS = 30_000L
    }
}
