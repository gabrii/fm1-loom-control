package com.gabrii.spool8.update

import com.gabrii.spool8.asyncTest
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import kotlin.io.encoding.Base64
import kotlin.test.Test

/** The platform's own check, of signatures that tools/release_key.py made. */
class SignatureTest {
    private val list = SignedList.TEXT.encodeToByteArray()

    private suspend fun signed(vararg signatures: String, bytes: ByteArray = list, keys: List<String> = listOf(SignedList.KEY)) =
        isSigned(bytes, signatures.toList(), keys)

    @Test
    fun theToolsSignaturesFit() = asyncTest {
        assertTrue(signed(SignedList.SIGNATURE))
        assertTrue("a shorter number", signed(SignedList.SHORT_SIGNATURE))
        assertTrue(signed(SignedList.OTHER_SIGNATURE, keys = listOf(SignedList.OTHER_KEY)))
    }

    @Test
    fun oneKeyAndOneSignatureOfSeveralAreEnough() = asyncTest {
        val both = listOf(SignedList.KEY, SignedList.OTHER_KEY)
        assertTrue("a new app, a list signed as before", signed(SignedList.SIGNATURE, keys = both.reversed()))
        assertTrue("an app from before, a list signed with both", signed(SignedList.OTHER_SIGNATURE, SignedList.SIGNATURE))
    }

    @Test
    fun anotherKeysOrAnotherListsSignatureDoesNot() = asyncTest {
        assertFalse("another key", signed(SignedList.OTHER_SIGNATURE))
        assertFalse("none", signed())
        assertFalse("no key", signed(SignedList.SIGNATURE, keys = emptyList()))
        for (at in listOf(0, list.size / 2, list.size - 1)) {
            assertFalse("byte $at", signed(SignedList.SIGNATURE, bytes = list.copyOf().also { it[at] = (it[at] + 1).toByte() }))
        }
        assertFalse("one byte more", signed(SignedList.SIGNATURE, bytes = list + 10))
        assertFalse("nothing", signed(SignedList.SIGNATURE, bytes = ByteArray(0)))
    }

    @Test
    fun whatIsNoSignatureOrKeyIsNoErrorEither() = asyncTest {
        val der = Base64.decode(SignedList.SIGNATURE)
        val odd = listOf(
            "", "!", "AAAA", Base64.encode(der.copyOf(der.size - 1)), Base64.encode(der + 0),
            Base64.encode(der.copyOf().also { it[3] = 0x7F }), Base64.encode(ByteArray(72)),
            Base64.encode(byteArrayOf(0x30, 6, 2, 1, 0, 2, 1, 0)),
        )
        assertFalse(signed(*odd.toTypedArray()))
        val point = Base64.decode(SignedList.KEY)
        for (key in listOf("", "!", "AAAA", Base64.encode(point.copyOf(90)), Base64.encode(point.copyOf().also { it[60] = (it[60] + 1).toByte() }))) {
            assertFalse("key $key", signed(SignedList.SIGNATURE, keys = listOf(key)))
        }
        assertTrue("those before it don't hide a good one", signed(*odd.take(7).toTypedArray(), SignedList.SIGNATURE))
    }

    @Test
    fun aSignatureHasOneWayToBeWritten() {
        val der = Base64.decode(SignedList.SHORT_SIGNATURE)
        val raw = rawSignature(der)!!
        assertEquals(64, raw.numbers.size)
        assertEquals(0.toByte(), raw.numbers[0])
        assertEquals(der.toList(), raw.der().toList())
        // (a number with a zero more before it)
        val longer = byteArrayOf(0x30, (der[1] + 1).toByte(), 2, (der[3] + 1).toByte(), 0) + der.copyOfRange(4, der.size)
        assertNull(rawSignature(longer))
    }
}
