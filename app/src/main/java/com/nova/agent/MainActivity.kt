package com.nova.agent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    private val tick = mutableIntStateOf(0)

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick.intValue++ }

    private val treeLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            Prefs.setNotesTree(this, uri.toString())
            Thread { Brain.ensure(this) }.start()
        }
        tick.intValue++
    }

    private val runtimePerms: Array<String>
        get() = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CALL_PHONE)
            add(Manifest.permission.SEND_SMS)
        }.toTypedArray()

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
    }

    override fun onResume() { super.onResume(); tick.intValue++ }

    @Composable
    private fun Screen() {
        @Suppress("UNUSED_VARIABLE") val t = tick.intValue // re-read statuses when this changes
        val me = this@MainActivity
        var key by rememberSaveable { mutableStateOf(Prefs.apiKey(me)) }
        var model by rememberSaveable { mutableStateOf(Prefs.model(me)) }
        var actions by rememberSaveable { mutableStateOf(Prefs.allowActions(me)) }
        var risky by rememberSaveable { mutableStateOf(Prefs.askRisky(me)) }
        var wake by rememberSaveable { mutableStateOf(Prefs.wakeEnabled(me)) }
        var wakeName by rememberSaveable { mutableStateOf(Prefs.wakeName(me)) }

        val runtimeOk = runtimePerms.all { granted(it) }
        val overlayOk = Settings.canDrawOverlays(this)
        val a11yOk = NovaAccessibilityService.instance != null
        val notifOk = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        val batteryOk = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val running = OverlayService.running

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Nova", style = MaterialTheme.typography.headlineLarge)
            Text("Your friendly voice agent. Grant everything below, then start.", style = MaterialTheme.typography.bodyMedium)

            OutlinedTextField(
                value = key, onValueChange = { key = it; Prefs.setApiKey(me, it) },
                label = { Text("Gemini API key") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = model, onValueChange = { model = it; Prefs.setModel(me, it) },
                label = { Text("Live model") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )

            Text("Safety", style = MaterialTheme.typography.titleMedium)
            ToggleRow("Allow phone actions", "Tapping, typing, calls, SMS, opening apps", actions) { actions = it; Prefs.setAllowActions(me, it) }
            ToggleRow("Ask before risky steps", "Delete, pay, send, sign out need your yes", risky) { risky = it; Prefs.setAskRisky(me, it) }
            Text("Banking, payment and password apps are always hands-off.", style = MaterialTheme.typography.bodySmall)

            Text("Hands-free", style = MaterialTheme.typography.titleMedium)
            ToggleRow("Wake name", "Say the name to open Nova (restart Nova to apply)", wake) { wake = it; Prefs.setWakeEnabled(me, it) }
            OutlinedTextField(
                value = wakeName, onValueChange = { wakeName = it; Prefs.setWakeName(me, it) },
                label = { Text("Wake name") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )

            Text("Second brain", style = MaterialTheme.typography.titleMedium)
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Notes folder", style = MaterialTheme.typography.titleMedium)
                        Text(Brain.location(me), style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = { treeLauncher.launch(null) }) { Text("Pick") }
                }
            }

            Text("Permissions", style = MaterialTheme.typography.titleMedium)
            PermRow("Mic, camera, notifications, contacts, calls, SMS", "Voice, vision and actions", runtimeOk) {
                permLauncher.launch(runtimePerms)
            }
            PermRow("Display over other apps", "Floating orb, bar and pointers", overlayOk) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            PermRow("Accessibility", "Lets Nova read the screen, tap, swipe and type", a11yOk) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            PermRow("Notification access", "Lets Nova read and summarize notifications", notifOk) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            PermRow("Unrestricted battery", "Keeps Nova alive in the background", batteryOk) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }

            val canStart = key.isNotBlank() && overlayOk && granted(Manifest.permission.RECORD_AUDIO)
            if (!running) {
                Button(
                    enabled = canStart, modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        Thread { Brain.ensure(me) }.start()
                        ContextCompat.startForegroundService(me, Intent(me, OverlayService::class.java).setAction(OverlayService.ACTION_START))
                        moveTaskToBack(true)
                    }
                ) { Text("Start Nova") }
            } else {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { startService(Intent(me, OverlayService::class.java).setAction(OverlayService.ACTION_STOP)) }
                ) { Text("Stop Nova") }
            }
            Text(
                "Tap the orb to talk, long-press it to quit. If Accessibility is greyed out: App info > ⋮ > Allow restricted settings.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    @Composable
    private fun ToggleRow(title: String, desc: String, on: Boolean, onChange: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(desc, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = on, onCheckedChange = onChange)
        }
    }

    @Composable
    private fun PermRow(title: String, desc: String, ok: Boolean, onGrant: () -> Unit) {
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(desc, style = MaterialTheme.typography.bodySmall)
                }
                if (ok) Text("✓ On") else Button(onClick = onGrant) { Text("Grant") }
            }
        }
    }
}
