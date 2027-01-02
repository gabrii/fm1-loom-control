package com.gabrii.spool8.update

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

internal actual suspend fun fits(key: ByteArray, signature: RawSignature, bytes: ByteArray): Boolean = try {
    val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key))
    Signature.getInstance("SHA256withECDSA").run {
        initVerify(publicKey)
        update(bytes)
        verify(signature.der())
    }
} catch (_: GeneralSecurityException) {
    false
}
