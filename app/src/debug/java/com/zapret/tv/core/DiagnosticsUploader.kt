package com.zapret.tv.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.zapret.tv.BuildConfig
import com.zapret.tv.services.ZapretVpnService
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyStore
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.mail.AuthenticationFailedException
import javax.mail.MessagingException
import javax.mail.SendFailedException
import javax.mail.Session
import javax.mail.Transport
import javax.net.ssl.SSLException

internal class DiagnosticsUploader(context: Context) {
    data class Receipt(val senderEmail: String, val recipientEmail: String)
    class UploadException(val userMessage: String) : IOException(userMessage)

    companion object {
        private const val PREFS = "zapret_gmail_diagnostics"
        private const val SENDER = "sender_email"
        private const val RECIPIENT = "recipient_email"
        private const val PASSWORD_IV = "password_iv"
        private const val PASSWORD_CIPHER = "password_ciphertext"
        private const val KEY_ALIAS = "zapret-tv-gmail-smtp-v1"
        private const val MAX_REPORT_BYTES = 64 * 1024
    }

    private val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasSavedSettings(): Boolean = !preferences.getString(SENDER, null).isNullOrBlank()
    fun savedSenderEmail(): String = preferences.getString(SENDER, "").orEmpty()
    fun savedRecipientEmail(): String = preferences.getString(RECIPIENT, "").orEmpty()

    fun isConfigured(): Boolean = try {
        requireDeveloperBuild()
        savedSenderEmail().isNotBlank() && savedRecipientEmail().isNotBlank() && decryptPassword().isNotBlank()
    } catch (_: Exception) {
        false
    }

    fun configure(senderEmail: String, recipientEmail: String, appPassword: String) {
        requireDeveloperBuild()
        val sender = normalizeOrThrow(senderEmail, "Укажите корректный адрес отправителя.")
        val recipient = if (recipientEmail.isBlank()) sender
            else normalizeOrThrow(recipientEmail, "Укажите корректный адрес получателя.")

        val password = if (appPassword.isBlank()) {
            if (!preferences.getString(SENDER, "").equals(sender, ignoreCase = true)) {
                throw UploadException("Для нового Gmail-аккаунта введите его пароль приложения.")
            }
            try { decryptPassword() } catch (_: Exception) {
                throw UploadException("Сохранённый пароль недоступен. Введите новый пароль приложения.")
            }
        } else {
            try { normalizeGmailAppPassword(appPassword) } catch (e: IllegalArgumentException) {
                throw UploadException(e.message ?: "Проверьте пароль приложения Gmail.")
            }
        }

        val encrypted = try { encryptPassword(password) } catch (_: Exception) {
            throw UploadException("Не удалось безопасно сохранить пароль в Android Keystore.")
        }
        preferences.edit()
            .putString(SENDER, sender)
            .putString(RECIPIENT, recipient)
            .putString(PASSWORD_IV, encrypted.first)
            .putString(PASSWORD_CIPHER, encrypted.second)
            .apply()
    }

    fun upload(report: String): Receipt {
        requireDeveloperBuild()
        val sender = savedSenderEmail()
        val recipient = savedRecipientEmail()
        if (sender.isBlank() || recipient.isBlank()) {
            throw UploadException("Сначала настройте Gmail для отправки диагностики.")
        }
        val password = try { decryptPassword() } catch (_: Exception) {
            throw UploadException("Пароль Gmail не найден или не читается. Введите пароль приложения заново.")
        }

        val bytes = report.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_REPORT_BYTES) {
            throw UploadException("Размер отчёта превышает допустимый предел 64 КБ.")
        }
        val json = try { JSONObject(report) } catch (_: Exception) {
            throw UploadException("Не удалось сформировать корректный JSON отчёта.")
        }
        if (json.optJSONObject("app")?.optString("package") != "com.zapret.tv.debug") {
            throw UploadException("Отправка разрешена только из Developer-сборки.")
        }

        val proxyPort = activeLocalSocksProxyPort()
        try {
            val session = Session.getInstance(GmailDiagnosticsMail.smtpProperties(proxyPort))
            val message = GmailDiagnosticsMail.createMessage(session, sender, recipient, report)
            Transport.send(message, sender, password)
            return Receipt(sender, recipient)
        } catch (e: Exception) {
            throw UploadException(GmailDiagnosticsMail.userMessage(e, proxyPort != null))
        }
    }

    private fun normalizeOrThrow(value: String, fallback: String): String = try {
        normalizeDiagnosticsEmail(value)
    } catch (_: IllegalArgumentException) {
        throw UploadException(fallback)
    }

    private fun encryptPassword(password: String): Pair<String, String> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        return Pair(
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP),
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        )
    }

    private fun decryptPassword(): String {
        val iv = Base64.decode(preferences.getString(PASSWORD_IV, null)
            ?: throw IllegalStateException("No encryption IV"), Base64.NO_WRAP)
        val encrypted = Base64.decode(preferences.getString(PASSWORD_CIPHER, null)
            ?: throw IllegalStateException("No encrypted password"), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun encryptionKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun activeLocalSocksProxyPort(): Int? {
        if (!BuildConfig.DEBUG || BuildConfig.APPLICATION_ID != "com.zapret.tv.debug") return null
        val port = when {
            AppController.vpnState == AppController.VpnState.RUNNING -> ZapretVpnService.PROXY_PORT
            AppController.proxyState == AppController.ProxyState.RUNNING -> {
                try { AppController.prefs.proxyPort } catch (_: UninitializedPropertyAccessException) { return null }
            }
            else -> return null
        }
        return port.takeIf { it in 1..65535 }
    }

    private fun requireDeveloperBuild() {
        if (!BuildConfig.DEBUG || BuildConfig.APPLICATION_ID != "com.zapret.tv.debug") {
            throw UploadException("Отправка диагностики доступна только в Developer-сборке.")
        }
    }
}

internal fun normalizeDiagnosticsEmail(value: String): String {
    val normalized = value.trim()
    val pattern = Regex("^[A-Za-z0-9.!#$%&'*+/=?^_{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$")
    require(pattern.matches(normalized)) { "Укажите корректный адрес электронной почты." }
    return normalized
}

internal fun normalizeGmailAppPassword(value: String): String {
    val normalized = value.filterNot { it.isWhitespace() }
    require(normalized.matches(Regex("[A-Za-z0-9]{16}"))) {
        "Пароль приложения Google должен содержать 16 символов."
    }
    return normalized
}

internal object GmailDiagnosticsMail {
    fun smtpProperties(proxyPort: Int? = null): Properties = Properties().apply {
        setProperty("mail.smtp.host", "smtp.gmail.com")
        setProperty("mail.smtp.port", "465")
        setProperty("mail.smtp.auth", "true")
        setProperty("mail.smtp.auth.mechanisms", "PLAIN LOGIN")
        setProperty("mail.smtp.ssl.enable", "true")
        setProperty("mail.smtp.ssl.checkserveridentity", "true")
        setProperty("mail.smtp.connectiontimeout", "15000")
        setProperty("mail.smtp.timeout", "20000")
        setProperty("mail.smtp.writetimeout", "20000")
        setProperty("mail.smtp.quitwait", "false")
        if (proxyPort != null && proxyPort in 1..65535) {
            setProperty("mail.smtp.socks.host", "127.0.0.1")
            setProperty("mail.smtp.socks.port", proxyPort.toString())
        }
    }

    fun createMessage(
        session: Session,
        sender: String,
        recipient: String,
        report: String
    ): javax.mail.internet.MimeMessage {
        val message = javax.mail.internet.MimeMessage(session)
        message.setFrom(javax.mail.internet.InternetAddress(sender, "Zapret TV", "UTF-8"))
        message.setRecipients(
            javax.mail.Message.RecipientType.TO,
            javax.mail.internet.InternetAddress.parse(recipient, false)
        )
        message.setSubject("Диагностика Zapret TV — " + BuildConfig.VERSION_NAME, "UTF-8")
        message.sentDate = java.util.Date()
        val parts = javax.mail.internet.MimeMultipart()
        parts.addBodyPart(javax.mail.internet.MimeBodyPart().apply {
            setText(
                "Отчёт диагностики Zapret TV приложен к письму в формате JSON.\n" +
                    "Отчёт сформирован только после нажатия пользователем кнопки отправки.",
                "UTF-8"
            )
        })
        parts.addBodyPart(javax.mail.internet.MimeBodyPart().apply {
            dataHandler = javax.activation.DataHandler(
                javax.mail.util.ByteArrayDataSource(
                    report.toByteArray(Charsets.UTF_8),
                    "application/json; charset=UTF-8"
                )
            )
            fileName = "zapret-tv-diagnostics.json"
            disposition = javax.mail.Part.ATTACHMENT
        })
        message.setContent(parts)
        message.saveChanges()
        return message
    }

    fun userMessage(error: Exception, viaLocalProxy: Boolean): String {
        val causes = causeChain(error)
        return when {
            causes.any { it is AuthenticationFailedException } ->
                "Gmail отклонил пароль приложения. Проверьте его или создайте новый в настройках Google."
            causes.any { it is SendFailedException } ->
                "Gmail не принял адрес получателя. Проверьте адрес в настройках диагностики."
            causes.any { it is UnknownHostException } ->
                "Не удалось найти сервер Gmail (ошибка DNS)."
            causes.any { it is SSLException } ->
                "Не удалось установить защищённое TLS-соединение с Gmail."
            causes.any { it is SocketTimeoutException } ->
                if (viaLocalProxy) "Истекло время ожидания ответа через прокси ByeDPI."
                else "Истекло время ожидания ответа Gmail."
            causes.any { it is ConnectException } ->
                if (viaLocalProxy) "Не удалось подключиться к локальному SOCKS5-прокси ByeDPI."
                else "Не удалось подключиться к серверу Gmail."
            causes.any { it is SocketException } ->
                "Сетевое соединение с Gmail было прервано."
            else -> "Gmail не принял письмо. Проверьте пароль приложения и настройки отправителя/получателя."
        }
    }

    private fun causeChain(error: Throwable): List<Throwable> {
        val found = ArrayList<Throwable>()
        val seen = HashSet<Throwable>()
        val pending = java.util.ArrayDeque<Throwable>()
        pending.add(error)
        while (pending.isNotEmpty() && found.size < 24) {
            val current = pending.removeFirst()
            if (!seen.add(current)) continue
            found.add(current)
            current.cause?.let { pending.add(it) }
            if (current is MessagingException) current.nextException?.let { pending.add(it) }
        }
        return found
    }
}
