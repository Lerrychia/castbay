package com.weenas.castbay.compat

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.spec.AlgorithmParameterSpec
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.security.auth.x500.X500Principal

/**
 * The Keystore spec CastBay Link's identity is generated from: an EC P-256 signing key with a
 * self-signed certificate. Android generates that certificate from API 23, so on Android 5.x
 * CastBay Link reports itself unavailable and AirPlay and DLNA carry on without it (the caller
 * catches whatever the Keystore or TLS throws).
 */
fun linkKeySpec(alias: String, now: Long): AlgorithmParameterSpec {
    if (Build.VERSION.SDK_INT < 23) {
        throw UnsupportedOperationException("CastBay Link needs Android 6.0 or later (API 23)")
    }
    return KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
        // TLS libraries ask for different digests, and for none at all (pre-hashed input).
        .setDigests(
            KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA1, KeyProperties.DIGEST_SHA256,
            KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512
        )
        .setCertificateSubject(X500Principal("CN=CastBay Receiver"))
        .setCertificateSerialNumber(BigInteger.valueOf(now))
        .setCertificateNotBefore(Date(now - 24 * 3600 * 1000L))
        .setCertificateNotAfter(Date(now + 20 * 365 * 24 * 3600 * 1000L))
        .build()
}
