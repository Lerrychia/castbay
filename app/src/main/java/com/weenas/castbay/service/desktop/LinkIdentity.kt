package com.weenas.castbay.service.desktop

import android.security.keystore.KeyProperties
import com.weenas.castbay.compat.linkKeySpec
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate

/**
 * The receiver's long-term identity for CastBay Link: an EC P-256 key pair in the Android
 * Keystore with a self-signed certificate (see desktop/docs/protocol.md, section 3). Nobody
 * checks the certificate against a CA; a sender pins its fingerprint when it pairs.
 */
object LinkIdentity {
    private const val ALIAS = "castbay-link"
    private const val PROVIDER = "AndroidKeyStore"

    /** Creates the key pair on first use. */
    @Synchronized
    fun ensure(): KeyStore {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (!store.containsAlias(ALIAS)) {
            val spec = linkKeySpec(ALIAS, System.currentTimeMillis())
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER).run {
                initialize(spec)
                generateKeyPair()
            }
        }
        return store
    }

    fun certificate(): X509Certificate = ensure().getCertificate(ALIAS) as X509Certificate

}
