package com.personale.musica

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personale.musica.ui.MusicaApp
import com.personale.musica.ui.MusicaTheme

class MainActivity : ComponentActivity() {

    private val audioPermission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // errore salvato dall'ultima chiusura improvvisa (se c'è)
        val crashFile = App.crashFile(application)
        val lastCrash = runCatching { if (crashFile.exists()) crashFile.readText() else null }.getOrNull()

        setContent {
            MusicaTheme {
                val vm: PlayerViewModel = viewModel()
                var granted by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(this, audioPermission) ==
                            PackageManager.PERMISSION_GRANTED
                    )
                }
                var crashText by remember { mutableStateOf(lastCrash) }
                var askBattery by remember { mutableStateOf(false) }

                val launcher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { result ->
                    granted = result[audioPermission] == true
                    askBattery = needsBatteryExemption()
                }

                LaunchedEffect(Unit) {
                    val perms = buildList {
                        add(audioPermission)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    launcher.launch(perms.toTypedArray())
                }
                LaunchedEffect(granted) { if (granted) vm.loadSongs() }

                MusicaApp(vm = vm, permissionGranted = granted, onRequestPermission = {
                    launcher.launch(arrayOf(audioPermission))
                })

                crashText?.let { text ->
                    AlertDialog(
                        onDismissRequest = {},
                        title = { Text("L'app si era chiusa") },
                        text = {
                            Text(
                                "Ecco il motivo. Tocca «Copia» e incollalo a chi ti aiuta a sistemare l'app.\n\n$text",
                                fontSize = 11.sp,
                                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())
                            )
                        },
                        confirmButton = {
                            TextButton({
                                copy(text); crashFile.delete(); crashText = null
                            }) { Text("Copia") }
                        },
                        dismissButton = {
                            TextButton({ crashFile.delete(); crashText = null }) { Text("Chiudi") }
                        },
                    )
                }

                if (askBattery && crashText == null) {
                    AlertDialog(
                        onDismissRequest = { askBattery = false },
                        title = { Text("Musica a schermo spento") },
                        text = {
                            Text(
                                "Per evitare che Android chiuda il lettore quando il telefono è in standby, " +
                                    "consenti all'app di non avere restrizioni sulla batteria."
                            )
                        },
                        confirmButton = {
                            TextButton({ askBattery = false; requestBatteryExemption() }) { Text("Consenti") }
                        },
                        dismissButton = {
                            TextButton({
                                askBattery = false
                                prefs().edit().putBoolean(KEY_BATTERY_SKIPPED, true).apply()
                            }) { Text("Non ora") }
                        },
                    )
                }
            }
        }
    }

    private fun prefs() = getSharedPreferences("musica", Context.MODE_PRIVATE)

    private fun needsBatteryExemption(): Boolean {
        if (prefs().getBoolean(KEY_BATTERY_SKIPPED, false)) return false
        val pm = getSystemService(PowerManager::class.java) ?: return false
        return !pm.isIgnoringBatteryOptimizations(packageName)
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { startActivity(direct) }.onFailure { runCatching { startActivity(fallback) } }
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Errore Musica", text))
        Toast.makeText(this, "Copiato", Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val KEY_BATTERY_SKIPPED = "battery_skipped"
    }
}
