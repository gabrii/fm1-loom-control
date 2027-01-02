package com.gabrii.spool8.midi

/** A port as a browser tells of it: it knows of no devices, and calls the ports as the computer does. */
internal data class WebMidiPort(
    val id: String,
    val name: String,
    val manufacturer: String,
    /** The device sends on it (what the page calls an input). */
    val isOutput: Boolean,
)

/** A device made of its ports again: those it sends on and those it listens on, each in the order of the port numbers. */
internal class WebMidiDevice(val key: String, val name: String, val manufacturer: String, ports: List<WebMidiPort>) {
    val outputs: List<WebMidiPort> = ports.filter { it.isOutput }.sortedBy { numberOf(it.name) }
    val inputs: List<WebMidiPort> = ports.filter { !it.isOutput }.sortedBy { numberOf(it.name) }

    fun describe(id: Int) = MidiDeviceDesc(
        id = id,
        name = name,
        manufacturer = manufacturer,
        isUsb = !isBluetooth(name),
        ports = inputs.mapIndexed { n, p -> MidiPortDesc(n, isOutput = false, name = p.name) } +
            outputs.mapIndexed { n, p -> MidiPortDesc(n, isOutput = true, name = p.name) },
        count = maxOf(1, outputs.count { numberOf(it.name) == 1 }),
    )

    companion object {
        /**
         * The APC's two ports are one device whatever a computer calls them ("APC Key 25 mk2 Control" on a Mac,
         * "MIDIIN2 (APC Key 25 mk2)" on Windows, "APC Key 25 mk2 MIDI 2" on Linux), and so are the FM-1's. Others go by their name,
         * and so does an FM-1 that the computer itself has on Bluetooth ("FM1-112D Bluetooth", which a Mac lists before the
         * cable's): it takes no update and no backup.
         */
        fun of(ports: List<WebMidiPort>): List<WebMidiDevice> = ports.groupBy { port ->
            when {
                isBluetooth(port.name) -> plainName(port.name)
                UsbMidiBridge.matchesApcDescriptor(null, null, port.name, null, port.manufacturer) -> "apc"
                UsbMidiBridge.matchesFm1Descriptor(null, null, port.name, null, port.manufacturer) -> "fm1"
                else -> plainName(port.name)
            }
        }.map { (key, all) ->
            WebMidiDevice(key, plainName(all.minBy { numberOf(it.name) }.name), all.first().manufacturer, all)
        }

        private fun isBluetooth(name: String) = name.contains("bluetooth", ignoreCase = true)

        private val WINDOWS = Regex("""^MIDI(?:IN|OUT)(\d+) \((.*)\)$""")
        private val LINUX = Regex("""^(.*) MIDI (\d+)$""")
        private val MAC = Regex("""^(.*\S) Port (\d+)$""")
        private val ROLE = Regex("""^(.*\S) (?:Control|Keys)$""")

        /** Which of its device's ports this is, from 1, as far as its name tells. */
        internal fun numberOf(name: String): Int =
            (WINDOWS.find(name)?.groupValues?.get(1) ?: (LINUX.find(name) ?: MAC.find(name))?.groupValues?.get(2))?.toIntOrNull() ?: 1

        internal fun plainName(name: String): String =
            WINDOWS.find(name)?.groupValues?.get(2) ?: (LINUX.find(name) ?: MAC.find(name) ?: ROLE.find(name))?.groupValues?.get(1) ?: name
    }
}
