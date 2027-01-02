package com.zapret.tv.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.zapret.tv.BuildConfig
import com.zapret.tv.core.DiagnosticReport
import com.zapret.tv.core.DiagnosticsUploader

internal object DiagnosticsDialog {
    fun show(activity: Activity) {
        if (!isDeveloperBuild()) return
        val uploader = DiagnosticsUploader(activity.applicationContext)
        if (uploader.isConfigured()) upload(activity, uploader)
        else showConfiguration(activity, uploader, sendAfterSave = true)
    }

    fun configure(activity: Activity) {
        if (!isDeveloperBuild()) return
        showConfiguration(activity, DiagnosticsUploader(activity.applicationContext), sendAfterSave = false)
    }

    private fun isDeveloperBuild(): Boolean =
        BuildConfig.DEBUG && BuildConfig.APPLICATION_ID == "com.zapret.tv.debug"

    private fun showConfiguration(activity: Activity, uploader: DiagnosticsUploader, sendAfterSave: Boolean) {
        val sender = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            hint = "имя@gmail.com"
            textSize = 18f
            setSingleLine(true)
            setText(uploader.savedSenderEmail())
        }
        val recipient = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            hint = "по умолчанию — адрес отправителя"
            textSize = 18f
            setSingleLine(true)
            setText(uploader.savedRecipientEmail())
        }
        val password = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(24))
            hint = if (uploader.hasSavedSettings()) "пусто — оставить сохранённый пароль" else "16 символов пароля приложения"
            textSize = 18f
            setSingleLine(true)
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(24), activity.dp(8), activity.dp(24), activity.dp(8))
            addView(TextView(activity).apply { text = "Аккаунт Gmail"; textSize = 14f })
            addView(sender)
            addView(TextView(activity).apply {
                text = "Куда отправлять отчёт"
                textSize = 14f
                setPadding(0, activity.dp(10), 0, 0)
            })
            addView(recipient)
            addView(TextView(activity).apply {
                text = "Пароль приложения Google"
                textSize = 14f
                setPadding(0, activity.dp(10), 0, 0)
            })
            addView(password)
            addView(TextView(activity).apply {
                text = "Нужен отдельный пароль приложения Google, не обычный пароль аккаунта. Обычно требуется двухэтапная проверка. Открыть: https://myaccount.google.com/apppasswords\n\nПароль шифруется и хранится только на этом телевизоре. В чат его отправлять не нужно."
                textSize = 13f
                setPadding(0, activity.dp(14), 0, 0)
            })
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Настройка отправки через Gmail")
            .setView(content)
            .setPositiveButton(if (sendAfterSave) "Сохранить и отправить" else "Сохранить", null)
            .setNegativeButton("Отмена", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    uploader.configure(
                        sender.text?.toString().orEmpty(),
                        recipient.text?.toString().orEmpty(),
                        password.text?.toString().orEmpty()
                    )
                } catch (e: DiagnosticsUploader.UploadException) {
                    AlertDialog.Builder(activity)
                        .setTitle("Проверьте настройки Gmail")
                        .setMessage(e.userMessage)
                        .setPositiveButton("Понятно", null)
                        .show()
                    return@setOnClickListener
                }
                dialog.dismiss()
                if (sendAfterSave) upload(activity, uploader)
                else Toast.makeText(activity, "Настройки Gmail сохранены на этом телевизоре.", Toast.LENGTH_LONG).show()
            }
        }
        dialog.show()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    }

    private fun upload(activity: Activity, uploader: DiagnosticsUploader) {
        val progress = ProgressDialog.show(
            activity, "Диагностика Zapret TV", "Отправляем отчёт напрямую через Gmail…", true, false
        )
        Thread({
            val result = try {
                Pair(uploader.upload(DiagnosticReport.full(activity.applicationContext)), null)
            } catch (t: Throwable) {
                Pair(
                    null,
                    (t as? DiagnosticsUploader.UploadException)?.userMessage
                        ?: "Не удалось отправить письмо. Проверьте подключение и настройки Gmail."
                )
            }
            activity.runOnUiThread {
                try { progress.dismiss() } catch (_: Throwable) {}
                if (!activity.isFinishing && !activity.isDestroyed) {
                    val receipt = result.first
                    if (receipt != null) showSuccess(activity, receipt)
                    else showFailure(activity, result.second ?: "Не удалось отправить отчёт.")
                }
            }
        }, "zapret-gmail-diagnostics").start()
    }

    private fun showSuccess(activity: Activity, receipt: DiagnosticsUploader.Receipt) {
        val text = TextView(activity).apply {
            text = "Gmail принял письмо с диагностическим отчётом.\n\nОтправитель:\n" +
                receipt.senderEmail + "\n\nПолучатель:\n" + receipt.recipientEmail +
                "\n\nФайл: zapret-tv-diagnostics.json"
            textSize = 14f
            setTextIsSelectable(true)
            setPadding(activity.dp(20), activity.dp(12), activity.dp(20), activity.dp(12))
        }
        AlertDialog.Builder(activity)
            .setTitle("Письмо передано Gmail")
            .setView(text)
            .setPositiveButton("Готово", null)
            .show()
    }

    private fun showFailure(activity: Activity, message: String) {
        AlertDialog.Builder(activity)
            .setTitle("Не удалось отправить диагностику")
            .setMessage(message)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    private fun Activity.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
