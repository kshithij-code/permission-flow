package com.example.cmptest

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.permissionkit.Permission
import dev.permissionkit.PermissionManager
import dev.permissionkit.PermissionResult
import dev.permissionkit.SettingsTarget
import dev.permissionkit.compose.PermissionEventEffect
import dev.permissionkit.audiomedia.AudioMediaPermissionProvider
import dev.permissionkit.bluetooth.BluetoothPermissionProvider
import dev.permissionkit.calendar.CalendarPermissionProvider
import dev.permissionkit.camera.CameraPermissionProvider
import dev.permissionkit.contacts.ContactsPermissionProvider
import dev.permissionkit.exactalarms.ExactAlarmsPermissionProvider
import dev.permissionkit.allfiles.AllFilesPermissionProvider
import dev.permissionkit.location.LocationPermissionProvider
import dev.permissionkit.microphone.MicrophonePermissionProvider
import dev.permissionkit.motion.MotionPermissionProvider
import dev.permissionkit.notifications.NotificationsPermissionProvider
import dev.permissionkit.photos.PhotosPermissionProvider
import dev.permissionkit.speech.SpeechPermissionProvider
import dev.permissionkit.systemalertwindow.SystemAlertWindowPermissionProvider
import dev.permissionkit.videos.VideosPermissionProvider
import kotlinx.coroutines.launch

@Composable
@Preview
fun App() {
    val permissionManager = remember {
        PermissionManager.create(
            providers = listOf(
                LocationPermissionProvider(),
                CameraPermissionProvider(),
                MicrophonePermissionProvider(),
                NotificationsPermissionProvider(),
                PhotosPermissionProvider(),
                VideosPermissionProvider(),
                AudioMediaPermissionProvider(),
                ContactsPermissionProvider(),
                CalendarPermissionProvider(),
                SpeechPermissionProvider(),
                MotionPermissionProvider(),
                BluetoothPermissionProvider(),
                SystemAlertWindowPermissionProvider(),
                ExactAlarmsPermissionProvider(),
                AllFilesPermissionProvider(),
            ),
        )
    }
    DisposableEffect(permissionManager) { onDispose { permissionManager.close() } }
    val permissionStates by permissionManager.states.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var latestEvent by remember { mutableStateOf("No permission events yet") }

    LaunchedEffect(permissionManager) {
        permissionManager.register(Permission.all.toSet()).join()
    }
    PermissionEventEffect(permissionManager) { event ->
        latestEvent = event.toString().take(240)
    }

    MaterialTheme {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeContentPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Permission Core Test", style = MaterialTheme.typography.headlineSmall)
            Text("Request permissions, inspect their current state, and open app settings.")
            Button(
                onClick = {
                    coroutineScope.launch {
                        permissionManager.reconcileNow()
                        statusMessage = "Permission states refreshed."
                    }
                },
            ) {
                Text("Refresh states")
            }
            statusMessage?.let { Text(it) }
            Text("Latest event", style = MaterialTheme.typography.titleMedium)
            Text(latestEvent, style = MaterialTheme.typography.bodySmall)

            Permission.all.forEach { permission ->
                val state = permissionStates[permission] ?: PermissionResult.NotDetermined
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(permission.id, style = MaterialTheme.typography.bodyLarge)
                            Text(state.name, style = MaterialTheme.typography.bodyMedium)
                        }
                        TextButton(
                            onClick = {
                                val opened = permissionManager.openSettings(
                                    SettingsTarget.ForPermission(permission),
                                )
                                statusMessage = if (opened) {
                                    "Opened settings for ${permission.id}."
                                } else {
                                    "Could not open settings for ${permission.id}."
                                }
                            },
                        ) {
                            Text("Settings")
                        }
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            coroutineScope.launch {
                                val result = permissionManager.request(permission)
                                val error = result.error?.let { ": ${it.kind}: ${it.message}" }.orEmpty()
                                statusMessage = "${permission.id}: ${result.state} (${result.outcome})$error"
                            }
                        },
                    ) {
                        Text("Request")
                    }
                }
            }
        }
    }
}
