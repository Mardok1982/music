package com.personale.musica

import android.app.Application
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Se l'app si chiude per un errore, salva il motivo in un file.
 * Alla riapertura viene mostrato, così si può copiare e capire cosa è successo.
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val time = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ITALY).format(Date())
                crashFile(this).writeText(
                    "Musica ${BuildConfig.VERSION_NAME} • Android ${Build.VERSION.RELEASE} • " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\n$time • thread ${thread.name}\n\n" +
                        e.stackTraceToString().take(8000)
                )
            }
            previous?.uncaughtException(thread, e)
        }
    }

    companion object {
        fun crashFile(app: Application) = File(app.filesDir, "ultimo_errore.txt")
    }
}
