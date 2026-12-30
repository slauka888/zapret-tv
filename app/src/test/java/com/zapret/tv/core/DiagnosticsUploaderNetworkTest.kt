package com.zapret.tv.core

import java.util.Properties
import javax.mail.Message
import javax.mail.Session
import javax.mail.internet.MimeMultipart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiagnosticsUploaderNetworkTest {
    @Test fun trimsAndValidatesEmailAddresses() {
        assertEquals("user+tv@gmail.com", normalizeDiagnosticsEmail("  user+tv@gmail.com  "))
        assertFalse(runCatching { normalizeDiagnosticsEmail("not-an-email") }.isSuccess)
    }

    @Test fun normalizesGoogleAppPasswordSpaces() {
        assertEquals("abcdEFGH12345678", normalizeGmailAppPassword("abcd EFGH 1234 5678"))
        assertFalse(runCatching { normalizeGmailAppPassword("too-short") }.isSuccess)
    }

    @Test fun smtpUsesGmailTlsAndBoundedTimeouts() {
        val props = GmailDiagnosticsMail.smtpProperties()
        assertEquals("smtp.gmail.com", props.getProperty("mail.smtp.host"))
        assertEquals("465", props.getProperty("mail.smtp.port"))
        assertEquals("true", props.getProperty("mail.smtp.ssl.enable"))
        assertEquals("true", props.getProperty("mail.smtp.ssl.checkserveridentity"))
        assertEquals("15000", props.getProperty("mail.smtp.connectiontimeout"))
        assertEquals("20000", props.getProperty("mail.smtp.timeout"))
    }

    @Test fun smtpUsesLocalByeDpiSocksWhenProvided() {
        val props = GmailDiagnosticsMail.smtpProperties(1080)
        assertEquals("127.0.0.1", props.getProperty("mail.smtp.socks.host"))
        assertEquals("1080", props.getProperty("mail.smtp.socks.port"))
    }

    @Test fun smtpOmitsProxyWhenByeDpiIsStopped() {
        val props = GmailDiagnosticsMail.smtpProperties(null)
        assertFalse(props.containsKey("mail.smtp.socks.host"))
        assertFalse(props.containsKey("mail.smtp.socks.port"))
    }

    @Test fun createsEmailWithJsonAttachment() {
        val message = GmailDiagnosticsMail.createMessage(
            Session.getInstance(Properties()),
            "sender@gmail.com",
            "receiver@gmail.com",
            """{"schema":"zapret-tv-diagnostics/v1"}"""
        )
        assertEquals("sender@gmail.com", (message.from.first() as javax.mail.internet.InternetAddress).address)
        assertEquals("receiver@gmail.com",
            (message.getRecipients(Message.RecipientType.TO).first() as javax.mail.internet.InternetAddress).address)
        val parts = message.content as MimeMultipart
        assertEquals(2, parts.count)
        val attachment = parts.getBodyPart(1)
        assertEquals("zapret-tv-diagnostics.json", attachment.fileName)
        assertEquals("""{"schema":"zapret-tv-diagnostics/v1"}""",
            attachment.inputStream.bufferedReader(Charsets.UTF_8).readText())
    }
}
