package com.example.libtest

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.libtest.ui.theme.KmppermissionsTheme
import dev.permissionkit.Permission
import dev.permissionkit.PermissionConfigurationError
import dev.permissionkit.PermissionDenied
import dev.permissionkit.PermissionEvent
import dev.permissionkit.PermissionGroup
import dev.permissionkit.PermissionGroupEvent
import dev.permissionkit.PermissionGranted
import dev.permissionkit.PermissionLimited
import dev.permissionkit.PermissionManager
import dev.permissionkit.PermissionPermanentlyDenied
import dev.permissionkit.PermissionRequestCompleted
import dev.permissionkit.PermissionRequestFailed
import dev.permissionkit.PermissionRestored
import dev.permissionkit.PermissionResult
import dev.permissionkit.PermissionRevoked
import dev.permissionkit.SettingsTarget
import dev.permissionkit.compose.PermissionEventEffect
import dev.permissionkit.compose.rememberGroupState
import dev.permissionkit.compose.rememberPermissionStates
import dev.permissionkit.location.LocationPermissionProvider
import dev.permissionkit.notifications.NotificationsPermissionProvider
import dev.permissionkit.photos.PhotosPermissionProvider
import kotlinx.coroutines.launch

private val demoPermissionGroup = PermissionGroup(
    name = "demo",
    required = setOf(Permission.FineLocation),
    optional = setOf(/*Permission.Camera*/ Permission.Notifications),
)

private val demoPermissions = listOf(
    Permission.FineLocation,
    Permission.Notifications,
    Permission.Photos,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            KmppermissionsTheme {
                val manager = remember {
                    PermissionManager.create(
                        providers = listOf(
                            LocationPermissionProvider(),
                            NotificationsPermissionProvider(),
                            PhotosPermissionProvider(),
                        ),
                    )
                }
                DisposableEffect(manager) { onDispose { manager.close() } }
                LaunchedEffect(manager) {
                    manager.register(demoPermissionGroup).join()
                    manager.observe(Permission.Photos).collect {
                        Log.d("MainActivity", "onCreate: $it")
                    }
                }
                PermissionDemo(manager)
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun PermissionDemo(manager: PermissionManager) {
    val scope = rememberCoroutineScope()
    val permissionStates by rememberPermissionStates(manager)
    val groupState by rememberGroupState(manager, demoPermissionGroup.name)
    var latestEvent by remember { mutableStateOf("Tap a button to request a permission.") }
    var permissionToOpenInSettings by remember { mutableStateOf<Permission?>(null) }


    PermissionEventEffect(manager) { event ->
        latestEvent = event.toDemoMessage()
        when (event) {
            is PermissionDenied, is PermissionPermanentlyDenied -> {
                permissionToOpenInSettings = event.permission
            }
            is PermissionRequestCompleted -> {
                permissionToOpenInSettings = event.results.entries.firstOrNull { (_, state) ->
                    state == PermissionResult.Denied || state == PermissionResult.PermanentlyDenied
                }?.key
            }
            else -> Unit
        }
    }

    val permanentlyDenied = demoPermissions.firstOrNull {
        permissionStates[it] == PermissionResult.PermanentlyDenied
    }

    Scaffold { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("PermissionKit demo", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Register permissions, request them when needed, and react to state changes without " +
                    "automatically interrupting the user.",
                style = MaterialTheme.typography.bodyMedium,
            )

            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Permission group", style = MaterialTheme.typography.titleMedium)
                    Text("Required: fine location")
                    Text("Optional: camera, notifications")
                    Text("Group status: ${groupState?.status ?: "Registering…"}")
                    Text("Required permissions satisfied: ${groupState?.requiredSatisfied ?: false}")
                }
            }

            Text("Current state", style = MaterialTheme.typography.titleMedium)
            demoPermissions.forEach { permission ->
                PermissionStatusRow(
                    name = permission.displayName(),
                    state = permissionStates[permission],
                )
            }

            Button(
                onClick = {
                    scope.launch {
                        val result = manager.request(demoPermissionGroup, includeOptional = false)
                        latestEvent = result.results.values.joinToString(
                            prefix = "Required permission request: ",
                            separator = ", ",
                        ) { "${it.permission.displayName()} — ${it.state}" }
                    }
                },
                enabled = groupState != null,
            ) {
                Text("Request required location")
            }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val result = manager.request(Permission.Photos)
                        latestEvent = "Photos request: ${result.state} (${result.outcome})"
                    }
                },
            ) {
                Text("Request photos")
            }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val result = manager.request(Permission.Notifications)
                        latestEvent = "Notifications request: ${result.state} (${result.outcome})"
                    }
                },
            ) {
                Text("Request optional notifications")
            }

            if (permanentlyDenied != null) {
                OutlinedButton(
                    onClick = {
                        val opened = manager.openSettings(SettingsTarget.ForPermission(permanentlyDenied))
                        if (!opened) latestEvent = "Could not open Settings on this device."
                    },
                ) {
                    Text("Open settings for ${permanentlyDenied.displayName()}")
                }
            }

            Spacer(Modifier.height(4.dp))
            Text("Latest event", style = MaterialTheme.typography.titleMedium)
            Text(latestEvent, style = MaterialTheme.typography.bodyMedium)
        }
    }

    permissionToOpenInSettings?.let { permission ->
        AlertDialog(
            onDismissRequest = { permissionToOpenInSettings = null },
            title = { Text("Permission denied") },
            text = {
                Text("${permission.displayName()} was denied. You can open Settings to enable it for this app.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        permissionToOpenInSettings = null
                        if (!manager.openSettings(SettingsTarget.ForPermission(permission))) {
                            latestEvent = "Could not open Settings on this device."
                        }
                    },
                ) {
                    Text("Open settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { permissionToOpenInSettings = null }) {
                    Text("Not now")
                }
            },
        )
    }
}

@androidx.compose.runtime.Composable
private fun PermissionStatusRow(name: String, state: PermissionResult?) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(name)
        Text(state?.name ?: "Checking…", style = MaterialTheme.typography.bodyMedium)
    }
}

private fun Permission.displayName(): String = when (this) {
    Permission.FineLocation -> "Fine location"
    Permission.Camera -> "Camera"
    Permission.Notifications -> "Notifications"
    Permission.Photos -> "Photos"
    else -> id
}

private fun PermissionEvent.toDemoMessage(): String = when (this) {
    is PermissionGranted -> "${permission.displayName()} granted."
    is PermissionLimited -> "${permission.displayName()} granted with limited access."
    is PermissionDenied -> "${permission.displayName()} denied. The app can explain why it is needed before asking again."
    is PermissionPermanentlyDenied -> "${permission.displayName()} permanently denied. Offer Settings as an explicit next step."
    is PermissionRevoked -> "${permission.displayName()} access was revoked."
    is PermissionRestored -> "${permission.displayName()} access was restored."
    is PermissionGroupEvent -> "Group $groupName changed to ${current.status}."
    is PermissionRequestCompleted -> results.entries.joinToString(
        prefix = "Permission request completed: ",
        separator = ", ",
    ) { "${it.key.displayName()} — ${it.value.displayStatus()}" }
    is PermissionRequestFailed -> "Permission request failed: ${error.message}"
    is PermissionConfigurationError -> "Permission configuration issue: ${error.message}"
    else -> "Permission state updated."
}

private fun PermissionResult.displayStatus(): String = when (this) {
    PermissionResult.NotDetermined -> "Not determined"
    PermissionResult.Granted -> "Granted"
    PermissionResult.Limited -> "Limited"
    PermissionResult.Denied -> "Denied"
    PermissionResult.PermanentlyDenied -> "Permanently denied"
    PermissionResult.Restricted -> "Restricted"
    PermissionResult.Unsupported -> "Unsupported"
}
