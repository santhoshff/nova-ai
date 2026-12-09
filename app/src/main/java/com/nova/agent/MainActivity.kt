package com.nova.agent

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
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

    // No SMS / phone-call permissions on purpose: Nova opens the dialer / messages app and you press the button.
    private val runtimePerms: Array<String>
        get() = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_CONTACTS)
        }.toTypedArray()

    /**
     * Fallback for the "Restricted setting" lock: once YOU have granted WRITE_SECURE_SETTINGS over adb (one time),
     * Nova can switch on its own Accessibility and Notification access.
     */
    private fun enableViaSecureSettings() {
        try {
            val a11y = ComponentName(this, NovaAccessibilityService::class.java).flattenToString()
            addToSetting(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, a11y)
            Settings.Secure.putString(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, "1")
            val nl = ComponentName(this, NovaNotificationListener::class.java).flattenToString()
            addToSetting("enabled_notification_listeners", nl)
            Toast.makeText(this, "Switched on. Give it a few seconds, then reopen Nova.", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not switch on: ${e.message}", Toast.LENGTH_LONG).show()
        }
        tick.intValue++
    }

    private fun addToSetting(key: String, value: String) {
        val cur = Settings.Secure.getString(contentResolver, key) ?: ""
        if (cur.split(":").contains(value)) return
        Settings.Secure.putString(contentResolver, key, if (cur.isEmpty()) value else "$cur:$value")
    }

    /** Make Nova re-read the wake settings without a restart. */
    private fun refreshWake() {
        if (OverlayService.running) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_WAKE_REFRESH))
        }
    }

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
        var fast by rememberSaveable { mutableStateOf(Prefs.fastStart(me)) }
        var wake by rememberSaveable { mutableStateOf(Prefs.wakeEnabled(me)) }
        var wakeName by rememberSaveable { mutableStateOf(Prefs.wakeName(me)) }

        val runtimeOk = runtimePerms.all { granted(it) }
        val overlayOk = Settings.canDrawOverlays(this)
        val a11yOk = NovaAccessibilityService.instance != null
        val notifOk = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        val batteryOk = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val running = OverlayService.running
        val secureOk = checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Nova", style = MaterialTheme.typography.headlineLarge)
            Text("Your friendly voice agent. Grant everything below, then start.", style = MaterialTheme.typography.bodyMedium)

            OutlinedTextField(
                value = key, onValueChange = { key = it; Prefs.setApiKey(me, it) },
                label = { Text("Gemini API key (stored encrypted)") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = model, onValueChange = { model = it; Prefs.setModel(me, it) },
                label = { Text("Live model") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )

            Text("Speed", style = MaterialTheme.typography.titleMedium)
            ToggleRow("Fast start", "Keeps a secure connection to Gemini ready so answers start instantly. No audio is sent until you talk.", fast) { fast = it; Prefs.setFastStart(me, it) }

            Text("Security", style = MaterialTheme.typography.titleMedium)
            ToggleRow("Allow phone actions", "Tapping, typing, opening apps. Off = Nova can only look and talk", actions) { actions = it; Prefs.setAllowActions(me, it) }
            ToggleRow("Ask before risky steps", "Delete, pay, send, sign out show an Allow/Deny prompt only you can tap", risky) { risky = it; Prefs.setAskRisky(me, it) }
            Text(
                "Always on: calls and SMS need your Allow tap and your press on call/send. Banking, payment, password, " +
                    "settings and installer apps are hands-off. Card numbers, OTPs and PINs are masked before anything is sent. " +
                    "Mic closes after 2 quiet minutes. Key encrypted on this phone. No backups. HTTPS only.",
                style = MaterialTheme.typography.bodySmall
            )
            if (!Prefs.secureStorageOk(me)) {
                Text("Warning: secure key storage is unavailable on this phone; the key is kept in memory only.", style = MaterialTheme.typography.bodySmall)
            }

            Text("Hands-free", style = MaterialTheme.typography.titleMedium)
            ToggleRow("Wake name", "Offline. Say the name to open Nova. The mic indicator stays on while this is on.", wake) { wake = it; Prefs.setWakeEnabled(me, it); refreshWake() }
            OutlinedTextField(
                value = wakeName, onValueChange = { wakeName = it; Prefs.setWakeName(me, it) },
                label = { Text("Wake name (one English word)") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(onClick = { refreshWake() }, modifier = Modifier.fillMaxWidth()) { Text("Apply wake name now") }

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
            PermRow("Mic, camera, notifications, contacts", "Voice, vision and finding contacts", runtimeOk) {
                permLauncher.launch(runtimePerms)
            }
            PermRow("Display over other apps", "Floating orb, bar and prompts", overlayOk) {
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

            if (!a11yOk || !notifOk) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Accessibility or Notification access greyed out?", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Android blocks these for apps installed outside the Play Store. Tap the button, then ⋮ (top right) > " +
                                "Allow restricted settings, confirm with your PIN, come back and switch the two on.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(onClick = {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                        }) { Text("Open Nova app info") }
                    }
                }
            }

            if (!a11yOk || !notifOk) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Still locked? One-time shortcut with a PC", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "1. Phone: Settings > About phone > tap MIUI/OS version 7 times, then Additional settings > Developer options > USB debugging ON.\n" +
                                "2. Plug into the PC and run:\n" +
                                "adb shell pm grant com.nova.agent android.permission.WRITE_SECURE_SETTINGS\n" +
                                "3. Come back here and tap the button below.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(onClick = { enableViaSecureSettings() }, enabled = secureOk) {
                            Text(if (secureOk) "Switch on Accessibility + Notification access" else "Waiting for the adb step")
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = { Thread { Speaker.testTone(me) }.start() },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Test Nova's voice (plays a beep)") }

            Text("Instant commands (no AI)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Turn on Wake name, then say \"Nova\" plus: open WhatsApp, 16 times 5, flashlight on, set a timer for 5 minutes, " +
                    "set an alarm for 7 30 am, volume up, next song, go back, scroll down, what time is it, battery, call Mom, " +
                    "circle this, tell me when Mom messages me. Anything else goes to Gemini with the words you already said.",
                style = MaterialTheme.typography.bodySmall
            )

            Text("Routines Nova learned", style = MaterialTheme.typography.titleMedium)
            val routines = Routines.list(me)
            if (routines.isEmpty()) {
                Text(
                    "None yet. After Nova finishes a task, say \"remember this as focus mode\". Later just say \"Nova, focus mode\" and it runs with no AI.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            routines.forEach { r ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(r.phrase, style = MaterialTheme.typography.titleSmall)
                            Text("${r.steps.size} steps", style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedButton(onClick = { Routines.delete(me, r.phrase); tick.intValue++ }) { Text("Delete") }
                    }
                }
            }

            Text("Notification watches", style = MaterialTheme.typography.titleMedium)
            val watches = Watches.list(me)
            Text(
                if (watches.isEmpty()) "None. Say \"Nova, tell me when Mom messages me\"."
                else watches.joinToString("\n") { "Waiting for: " + (it.who + " " + it.keyword).trim() },
                style = MaterialTheme.typography.bodySmall
            )
            if (watches.isNotEmpty()) {
                OutlinedButton(onClick = { Watches.clear(me); tick.intValue++ }) { Text("Stop all watches") }
            }

            Text("Activity log (stays on this phone)", style = MaterialTheme.typography.titleMedium)
            val log = ActivityLog.recent(me, 12)
            if (log.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodySmall)
            log.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(onClick = { ActivityLog.clear(me); tick.intValue++ }) { Text("Clear log") }

            Text("What Nova can do instantly", style = MaterialTheme.typography.titleMedium)
            Text(
                "Say the name, then: \"open WhatsApp\", \"16 times 5\", \"flashlight on\", \"timer 5 minutes\", \"alarm 7 am\", " +
                    "\"volume up\", \"next song\", \"what time is it\", \"call <contact>\", \"go home\", \"circle this\". " +
                    "These run on the phone with no AI. Anything else goes to Gemini.",
                style = MaterialTheme.typography.bodySmall
            )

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
                "Tap the ball to open the bar. Drag the ball or the bar to move it. Long-press the idle ball to circle something on your screen. Quit from the notification or the Stop button.",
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
