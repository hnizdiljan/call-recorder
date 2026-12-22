package cz.hnizdil.callrecorder.ui

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ErrorSanitizerTest {
    @Test
    fun preservesCleanShortErrorMessage() {
        assertEquals("Převod zvuku selhal: kodek", safeErrorMessage("Převod zvuku selhal", IOException("kodek")))
        assertEquals("disk je plný", safeErrorDetail(IOException("disk je plný")))
    }

    @Test
    fun stripsUrlsTokensPathsAndMultilineStackTraces() {
        val raw = IOException(
            "Chyba požadavku https://a.cognitiveservices.azure.com/v1?api-key=secret " +
                "Bearer eyJhbGciOiJIUzI1NiJ9.abcdef012345678901234567890123456789 " +
                "/data/user/0/cz.hnizdil.callrecorder/files/recordings/a.wav\n" +
                "\tat cz.hnizdil.callrecorder.Foo.bar(Foo.kt:42)",
        )
        val detail = safeErrorDetail(raw)
        assertFalse(detail, "https://" in detail)
        assertFalse(detail, "Bearer" in detail)
        assertFalse(detail, "eyJhb" in detail)
        assertFalse(detail, "/data/user" in detail)
        assertFalse(detail, "Foo.kt" in detail)
        assertEquals("Chyba požadavku", detail)
    }

    @Test
    fun fallsBackToExceptionClassNameWhenOnlySensitiveDataPresent() {
        val onlySecret = IllegalStateException("https://evil.example/secret?token=12345678901234567890123456789012")
        assertEquals("IllegalStateException", safeErrorDetail(onlySecret))
        assertEquals("IOException", safeErrorDetail(IOException()))
    }

    /** L3: Rediguje i krátké JSON tajné položky a převádí běžné síťové/IO výjimky na srozumitelnou češtinu. */
    @Test
    fun redactsQuotedJsonSecretsAndMapsKnownIoErrors() {
        val jsonLeak = IOException("""Chyba {"api_key":"short","token":"abc"}""")
        val detail = safeErrorDetail(jsonLeak)
        assertFalse(detail, "short" in detail)
        assertFalse(detail, "abc" in detail)
        assertFalse(detail, "api_key" in detail)

        assertEquals("v telefonu není volné místo", safeErrorDetail(IOException("ENOSPC: No space left on device")))
        assertEquals("server není dostupný", safeErrorDetail(java.net.UnknownHostException("secret.internal.host")))
        assertEquals("vypršel čas spojení", safeErrorDetail(java.net.SocketTimeoutException("read timed out")))
        assertEquals("chyba zabezpečeného spojení", safeErrorDetail(javax.net.ssl.SSLException("handshake failed")))
    }
}
