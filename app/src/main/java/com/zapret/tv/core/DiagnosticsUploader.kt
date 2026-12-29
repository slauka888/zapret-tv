package com.zapret.tv.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.zapret.tv.BuildConfig
import com.zapret.tv.services.ZapretVpnService
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * Developer-only diagnostics uploader. The private P-256 key is created and
 * used by Android Keystore; private key bytes are never exported.
 */
internal class DiagnosticsUploader(context: Context) {
    data class Receipt(val id: String, val url: String)

    class UploadException(
        val userMessage: String,
        val httpCode: Int = 0
    ) : IOException(userMessage)

    companion object {
        private const val KEY_ALIAS = "zapret-tv-diagnostics-device-v1"
        private const val PREFS = "zapret_diagnostics_pairing"
        private const val DEVICE_ID_KEY = "device_id"
        private const val MAX_REPORT_BYTES = 64 * 1024
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val random = SecureRandom()
    }

    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val baseUrl = BuildConfig.DIAGNOSTICS_UPLOAD_URL.trimEnd('/')
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun isPaired(): Boolean =
        BuildConfig.DEBUG &&
            BuildConfig.APPLICATION_ID == "com.zapret.tv.debug" &&
            baseUrl.isNotBlank() &&
            !preferences.getString(DEVICE_ID_KEY, null).isNullOrBlank() &&
            loadKeyPair() != null

    fun pairAndUpload(code: String, report: String): Receipt {
        requireDeveloperBuild()
        if (!code.matches(Regex("[0-9]{12}"))) {
            throw UploadException("Код сопряжения должен содержать 12 цифр.")
        }
        val pair = loadKeyPair() ?: createKeyPair()
        val publicKey = Base64.encodeToString(
            pair.public.encoded,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val body = JSONObject()
            .put("code", code)
            .put("publicKey", publicKey)
            .toString()
        val response = postJson("/v1/pair", body)
        val deviceId = response.optString("deviceId")
        if (!deviceId.matches(Regex("[a-f0-9]{64}"))) {
            throw UploadException("Сервер вернул некорректный идентификатор устройства.")
        }
        preferences.edit().putString(DEVICE_ID_KEY, deviceId).apply()
        return upload(report)
    }

    fun upload(report: String): Receipt {
        requireDeveloperBuild()
        val deviceId = preferences.getString(DEVICE_ID_KEY, null)
            ?: throw UploadException("Устройство ещё не сопряжено. Повторите отправку и введите код.")
        val pair = loadKeyPair() ?: run {
            preferences.edit().remove(DEVICE_ID_KEY).apply()
            throw UploadException("Ключ устройства отсутствует. Потребуется повторное сопряжение.")
        }
        val bytes = report.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_REPORT_BYTES) {
            throw UploadException("Размер отчёта превышает допустимый предел 64 КБ.")
        }
        val reportJson = try { JSONObject(report) } catch (_: Exception) {
            throw UploadException("Не удалось сформировать корректный JSON отчёта.")
        }
        if (reportJson.optJSONObject("app")?.optString("package") != "com.zapret.tv.debug") {
            throw UploadException("Загрузка разрешена только для Developer-сборки.")
        }

        val timestamp = (System.currentTimeMillis() / 1000L).toString()
        val nonceBytes = ByteArray(16).also { random.nextBytes(it) }
        val nonce = Base64.encodeToString(
            nonceBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val digest = sha256Hex(bytes)
        val canonical = "zapret-diagnostics-v1\n" + timestamp + "\n" + nonce + "\n" + digest
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(canonical.toByteArray(Charsets.UTF_8))
        val signature = derToP1363(signer.sign())
        val signatureText = Base64.encodeToString(
            signature,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

        val request = Request.Builder()
            .url(baseUrl + "/v1/upload")
            .header("Content-Type", "application/json")
            .header("X-Zapret-Device", deviceId)
            .header("X-Zapret-Timestamp", timestamp)
            .header("X-Zapret-Nonce", nonce)
            .header("X-Zapret-Signature", signatureText)
            .post(bytes.toRequestBody(JSON))
            .build()
        val response = execute(request)
        if (!response.optBoolean("ok")) {
            throw UploadException(messageFor(response.optString("error")), response.optInt("status"))
        }
        val id = response.optString("reportId")
        val url = response.optString("url")
        if (id.isBlank() || !url.startsWith("https://github.com/slauka888/zapret-diagnoz/")) {
            throw UploadException("Сервер сохранил отчёт, но вернул некорректную ссылку.")
        }
        return Receipt(id, url)
    }

    private fun postJson(path: String, json: String): JSONObject {
        val request = Request.Builder()
            .url(baseUrl + path)
            .header("Content-Type", "application/json")
            .post(json.toRequestBody(JSON))
            .build()
        return execute(request)
    }

    private fun execute(request: Request): JSONObject {
        val socksProxy = activeLocalSocksProxy()
        val requestClient = socksProxy?.let { client.newBuilder().proxy(it).build() } ?: client
        try {
            requestClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                val json = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
                if (!response.isSuccessful) {
                    throw UploadException(messageFor(json.optString("error"), response.code), response.code)
                }
                return json
            }
        } catch (e: UploadException) {
            throw e
        } catch (e: Exception) {
            throw UploadException(diagnosticsNetworkErrorMessage(e, socksProxy != null))
        }
    }

    /**
     * Android excludes the app itself from its VpnService TUN. When the
     * Developer app's ByeDPI proxy is running, route its own diagnostics HTTP
     * calls through that local SOCKS5 listener instead of silently bypassing it.
     */
    private fun activeLocalSocksProxy(): Proxy? {
        if (!BuildConfig.DEBUG || BuildConfig.APPLICATION_ID != "com.zapret.tv.debug") return null
        val port = when {
            AppController.vpnState == AppController.VpnState.RUNNING -> ZapretVpnService.PROXY_PORT
            AppController.proxyState == AppController.ProxyState.RUNNING -> {
                try {
                    AppController.prefs.proxyPort
                } catch (_: UninitializedPropertyAccessException) {
                    return null
                }
            }
            else -> return null
        }
        if (port !in 1..65535) return null
        return Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
    }

    private fun messageFor(error: String, status: Int = 0): String = when (error) {
        "pairing_not_configured" -> "Сервер сопряжения ещё не настроен. Повторите попытку позже."
        "pairing_code_invalid" -> "Код сопряжения неверный или срок его действия истёк."
        "pairing_code_used" -> "Этот одноразовый код уже использован. Нужен новый код сопряжения."
        "pairing_rate_limited" -> "Слишком много попыток сопряжения. Повторите позже."
        "device_not_registered" -> "Устройство не зарегистрировано. Потребуется новое сопряжение."
        "upload_rate_limited" -> "Лимит отправок на этот час исчерпан. Попробуйте позже."
        "replay_detected" -> "Повторный запрос отклонён. Нажмите отправку ещё раз."
        "github_not_configured" -> "Сервер ещё не настроен для записи в закрытый репозиторий."
        "github_write_failed" -> "GitHub не принял отчёт. Попробуйте позже."
        else -> when (status) {
            401, 403 -> "Сервер отклонил авторизацию устройства."
            413 -> "Отчёт слишком большой."
            429 -> "Слишком много запросов. Попробуйте позже."
            else -> "Не удалось отправить отчёт (код " + status + ")."
        }
    }

    private fun requireDeveloperBuild() {
        if (!BuildConfig.DEBUG ||
            BuildConfig.APPLICATION_ID != "com.zapret.tv.debug" ||
            baseUrl.isBlank()
        ) throw UploadException("Отправка диагностики доступна только в Developer-сборке.")
    }

    private fun loadKeyPair(): KeyPair? {
        return try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val privateKey = keyStore.getKey(KEY_ALIAS, null) as? java.security.PrivateKey ?: return null
            val publicKey = keyStore.getCertificate(KEY_ALIAS)?.publicKey ?: return null
            KeyPair(publicKey, privateKey)
        } catch (_: Exception) {
            null
        }
    }

    private fun createKeyPair(): KeyPair {
        try {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            generator.initialize(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
            )
            return generator.generateKeyPair()
        } catch (_: Exception) {
            throw UploadException("Не удалось создать защищённый ключ устройства в Android Keystore.")
        }
    }

    private fun sha256Hex(value: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value)
        return digest.joinToString("") {
            String.format(Locale.US, "%02x", it.toInt() and 0xff)
        }
    }

    private fun derToP1363(der: ByteArray): ByteArray {
        try {
            var offset = 0
            require((der[offset++].toInt() and 0xff) == 0x30)
            val sequenceLength = der[offset++].toInt() and 0xff
            require(sequenceLength == der.size - offset)
            fun readInteger(): ByteArray {
                require((der[offset++].toInt() and 0xff) == 0x02)
                val length = der[offset++].toInt() and 0xff
                require(length in 1..33 && offset + length <= der.size)
                var start = offset
                var actualLength = length
                while (actualLength > 32 && der[start] == 0.toByte()) {
                    start++
                    actualLength--
                }
                require(actualLength <= 32)
                val out = ByteArray(32)
                System.arraycopy(der, start, out, 32 - actualLength, actualLength)
                offset += length
                return out
            }
            val r = readInteger()
            val s = readInteger()
            require(offset == der.size)
            return r + s
        } catch (_: Exception) {
            throw UploadException("Не удалось подготовить подпись запроса.")
        }
    }
}

internal fun diagnosticsNetworkErrorMessage(error: Throwable, viaLocalProxy: Boolean): String {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    return when {
        causes.any { it is UnknownHostException } ->
            "Не удалось найти адрес сервера диагностики (ошибка DNS)."
        causes.any { it is SSLException } ->
            "Не удалось установить защищённое TLS-соединение с сервером диагностики."
        causes.any { it is SocketTimeoutException } ->
            if (viaLocalProxy) "Истекло время ожидания ответа через прокси ByeDPI."
            else "Истекло время ожидания ответа сервера диагностики."
        causes.any { it is ConnectException } ->
            if (viaLocalProxy) "Не удалось подключиться к локальному SOCKS5-прокси ByeDPI. Проверьте, что обход запущен."
            else "Не удалось установить соединение с сервером диагностики."
        causes.any { it is SocketException } ->
            "Сетевое соединение с сервером диагностики было прервано."
        else ->
            "Сетевая ошибка при обращении к серверу диагностики (" + error.javaClass.simpleName + ")."
    }
}
