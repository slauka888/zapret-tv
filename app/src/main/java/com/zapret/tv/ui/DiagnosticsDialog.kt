package com.zapret.tv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.zapret.tv.core.DiagnosticReport

internal object DiagnosticsDialog {
    fun show(activity: Activity) {
        val fullReport = DiagnosticReport.full(activity)
        val qrPayload = DiagnosticReport.qrPayload(activity)
        val bitmap = createQr(qrPayload)

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(activity.dp(18), activity.dp(10), activity.dp(18), activity.dp(8))
        }
        val image = ImageView(activity).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            contentDescription = "QR-код краткой диагностики Zapret TV"
        }
        content.addView(image, LinearLayout.LayoutParams(activity.dp(360), activity.dp(360)))
        content.addView(TextView(activity).apply {
            text = "Отсканируйте QR-код телефоном и отправьте распознанный текст в чат.\n" +
                "Для полного отчёта нажмите «Поделиться» и выберите ChatGPT."
            textSize = 14f
            setTextColor(Color.DKGRAY)
            gravity = Gravity.CENTER
            setPadding(activity.dp(8), activity.dp(8), activity.dp(8), activity.dp(8))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        AlertDialog.Builder(activity)
            .setTitle("Диагностика Zapret TV")
            .setView(content)
            .setPositiveButton("Поделиться полным отчётом") { _, _ -> share(activity, fullReport) }
            .setNeutralButton("Копировать QR-текст") { _, _ ->
                try {
                    val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Zapret TV diagnostics", qrPayload))
                    Toast.makeText(activity, "Краткая диагностика скопирована", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(activity, "Не удалось скопировать диагностику", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun share(activity: Activity, report: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Диагностика Zapret TV")
            putExtra(Intent.EXTRA_TEXT, "Диагностика Zapret TV.\nПрикладываю отчёт для анализа:\n\n$report")
        }
        try {
            activity.startActivity(Intent.createChooser(send, "Отправить диагностику Zapret TV"))
        } catch (_: Exception) {
            try {
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Zapret TV diagnostics", report))
                Toast.makeText(activity, "Отчёт скопирован в буфер обмена", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                Toast.makeText(activity, "Не удалось отправить отчёт", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun createQr(payload: String): Bitmap {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 2
        )
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 720, 720, hints)
        return Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.RGB_565).also { bitmap ->
            for (x in 0 until matrix.width) {
                for (y in 0 until matrix.height) {
                    bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
        }
    }

    private fun Activity.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
