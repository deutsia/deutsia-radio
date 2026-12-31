package com.opensource.i2pradio.net

import android.security.NetworkSecurityPolicy
import java.security.KeyStore
import java.security.MessageDigest
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CertificatesTest {
    /** Most stations and the directory have their certificates from Let's Encrypt, which Android 7.0 does not know. */
    @Test
    fun theRootsOfLetsEncryptAreTrusted() {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
        val roots = factory.trustManagers.filterIsInstance<X509TrustManager>().single().acceptedIssuers
        val prints = roots.map { root -> MessageDigest.getInstance("SHA-256").digest(root.encoded).joinToString("") { "%02x".format(it) } }
        assertTrue("ISRG Root X1", "96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6" in prints)
        // Those of the phone still count
        assertTrue("${roots.size}", roots.size > 50)
    }

    /** Many stations, and all of I2P, have no encryption of their own. */
    @Test
    fun ordinaryHttpStaysAllowed() = assertEquals(true, NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted)
}
