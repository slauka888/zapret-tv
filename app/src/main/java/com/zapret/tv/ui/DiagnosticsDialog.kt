package com.zapret.tv.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.zapret.tv.BuildConfig
import com.zapret.tv.core.DiagnosticReport
import com.zapret.tv.core.DiagnosticsUploader

internal object DiagnosticsDialog {
    fun show(activity: Activity) {
        if (!BuildConfig.DEBUG ||
            BuildConfig.APPLICATION_ID != "com.zapret.tv.debug" ||
            BuildConfig.DIAGNOSTICS_UPLOAD_URL.isBlank()
        ) return

        val uploader = DiagnosticsUploader(activity.applicationContext)
        if (uploader.isPaired()) upload(activity, uploader, null)
        else requestPairingCode(activity, uploader)
    }

    private fun requestPairingCode(activity: Activity, uploader: DiagnosticsUploader) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(12))
            hint = "12 цифр"
            textSize = 20f
            gravity = Gravity.CENTER
            setSingleLine(true)
            requestFocus()
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(24), activity.dp(8), activity.dp(24), activity.dp(8))
            addView(TextView(activity).apply {
                text = "Введите одноразовый код, выданный для привязки этого телевизора. Код используется только один раз. После сопряжения отправка отчётов будет выполняться одной кнопкой."
                textSize = 15f
                setPadding(0, 0, 0, activity.dp(12))
            })
            addView(input)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Первое подключение диагностики")
            .setView(content)
            .setPositiveButton("Подключить и отправить", null)
            .setNegativeButton("Отмена", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text?.toString()?.trim().orEmpty()
                if (!code.matches(Regex("[0-9]{12}"))) {
                    input.error = "Введите 12 цифр"
                    return@setOnClickListener
                }
                dialog.dismiss()
                upload(activity, uploader, code)
            }
        }
        dialog.show()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    private fun upload(activity: Activity, uploader: DiagnosticsUploader, pairingCode: String?) {
        val progress = ProgressDialog.show(
            activity,
            "Диагностика Zapret TV",
            if (pairingCode == null) "Отправляем отчёт в закрытый репозиторий…" else "Подключаем устройство и отправляем отчёт…",
            true,
            false
        )
        Thread({
            val receipt = try {
                val report = DiagnosticReport.full(activity.applicationContext)
                if (pairingCode == null) uploader.upload(report)
                else uploader.pairAndUpload(pairingCode, report)
            } catch (t: Throwable) {
                activity.runOnUiThread {
                    try { progress.dismiss() } catch (_: Throwable) {}
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        val message = (t as? DiagnosticsUploader.UploadException)?.userMessage
                            ?: "Не удалось связаться с сервером. Проверьте подключение и повторите попытку."
                        showFailure(activity, message)
                    }
                }
                return@Thread
            }
            activity.runOnUiThread {
                try { progress.dismiss() } catch (_: Throwable) {}
                if (!activity.isFinishing && !activity.isDestroyed) showSuccess(activity, receipt)
            }
        }, "zapret-diagnostics-upload").start()
    }

    private fun showSuccess(activity: Activity, receipt: DiagnosticsUploader.Receipt) {
        val text = TextView(activity).apply {
            text = "Отчёт успешно сохранён в закрытом репозитории.\n\nID отчёта:\n" +
                receipt.id + "\n\nСсылка:\n" + receipt.url
            textSize = 14f
            setTextIsSelectable(true)
            setPadding(activity.dp(20), activity.dp(12), activity.dp(20), activity.dp(12))
        }
        AlertDialog.Builder(activity)
            .setTitle("Диагностика отправлена")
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

    private fun Activity.dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
