package com.jayveerraj.walkietalkie

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.jayveerraj.walkietalkie.ui.TAB_CHAT
import com.jayveerraj.walkietalkie.ui.WalkieTalkieApp
import com.jayveerraj.walkietalkie.ui.WalkieTalkieTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private var pendingJoin: JoinCode? = null
    /** A tab the screen should switch to, for example from a chat notification. */
    private val requestedTab = MutableStateFlow<Int?>(null)

    private val scanner = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@registerForActivityResult
        val code = JoinCode.parse(text)
        when {
            code == null -> message(R.string.error_not_join_code)
            code.wifi != null && WalkieTalkie.hotspot.value == null && missing(joinPermissions()) -> {
                pendingJoin = code
                joinPermissionRequest.launch(joinPermissions())
            }
            else -> WalkieTalkie.join(code)
        }
    }

    private val startPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (results.values.any { it }) RadioService.permissionsGranted(this)
    }

    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) RadioService.permissionsGranted(this) else message(R.string.mic_permission)
    }

    private val hotspotPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (results.values.all { it }) startHotspot() else message(R.string.hotspot_permission)
    }

    private val joinPermissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val code = pendingJoin ?: return@registerForActivityResult
        pendingJoin = null
        if (!results.values.all { it }) message(R.string.wifi_permission)
        // Some phones join without it, so it is tried either way.
        WalkieTalkie.join(code)
    }

    private val callPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (missing(arrayOf(Manifest.permission.RECORD_AUDIO))) {
            message(R.string.call_mic_permission)
            return@registerForActivityResult
        }
        if (results[Manifest.permission.RECORD_AUDIO] == true) RadioService.permissionsGranted(this)
        val camera = !missing(arrayOf(Manifest.permission.CAMERA))
        if (!camera) message(R.string.call_no_camera)
        WalkieTalkie.joinCall(video = camera)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        WalkieTalkie.init(this)
        // The volume keys change the volume of what is heard.
        volumeControlStream = AudioManager.STREAM_MUSIC
        if (savedInstanceState == null) {
            requestStartPermissions()
            openRequested(intent)
        }
        setContent {
            WalkieTalkieTheme {
                WalkieTalkieApp(
                    onTalk = ::talk,
                    onRelease = WalkieTalkie::pttUp,
                    onScanQr = ::scanQr,
                    onStartHotspot = ::startHotspot,
                    onJoinCall = ::joinCall,
                    onTurnOn = { RadioService.start(this) },
                    onTurnOff = {
                        RadioService.turnOff(this)
                        finish()
                    },
                    requestedTab = requestedTab,
                    onAllowFinding = ::allowFinding,
                    onEnableBluetooth = ::enableBluetooth,
                    onEnableLocation = { runCatching { startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } },
                    onRecordVoice = ::recordVoice,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openRequested(intent)
    }

    /** A chat notification opens the chat. */
    private fun openRequested(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_CHAT, false) == true) requestedTab.value = TAB_CHAT
    }

    override fun onStart() {
        super.onStart()
        RadioService.start(this)
        WalkieTalkie.setVisible(true)
        WalkieTalkie.recheckNetwork()
    }

    override fun onStop() {
        // Talking only works with the app open; a held button must not keep sending.
        WalkieTalkie.pttUp()
        WalkieTalkie.setVisible(false)
        super.onStop()
    }

    /** A wired headset's button, and the volume keys when chosen in the menu, work as the talk button. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isTalkKey(keyCode)) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) talk()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!isTalkKey(keyCode)) return super.onKeyUp(keyCode, event)
        WalkieTalkie.pttUp()
        return true
    }

    private fun isTalkKey(keyCode: Int) = !WalkieTalkie.call.value.active && when (keyCode) {
        KeyEvent.KEYCODE_HEADSETHOOK -> true
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> WalkieTalkie.settings.value.volumeKeys
        else -> false
    }

    private fun joinCall() {
        val wanted = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        if (missing(wanted)) callPermissions.launch(wanted) else WalkieTalkie.joinCall(video = true)
    }

    private fun talk() {
        if (missing(arrayOf(Manifest.permission.RECORD_AUDIO))) {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        WalkieTalkie.pttDown()
    }

    private fun requestStartPermissions() {
        val wanted = (listOf(Manifest.permission.RECORD_AUDIO) + notificationPermissions() + findingPermissions()).toTypedArray()
        if (missing(wanted)) startPermissions.launch(wanted)
    }

    private fun notificationPermissions() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    /** Position, Bluetooth relay and precise Wi-Fi distance. */
    private fun findingPermissions() = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }

    private fun allowFinding() {
        val wanted = findingPermissions().toTypedArray()
        if (missing(wanted)) startPermissions.launch(wanted) else RadioService.permissionsGranted(this)
    }

    @SuppressLint("MissingPermission")
    private fun enableBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && missing(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))) {
            allowFinding()
            return
        }
        runCatching { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
    }

    /** Starts recording a voice message; false (after asking for the microphone) if it can't. */
    private fun recordVoice(): Boolean {
        if (missing(arrayOf(Manifest.permission.RECORD_AUDIO))) {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        return Group.voice.startRecording().also { if (!it) message(R.string.error_microphone) }
    }

    private fun startHotspot() {
        val needed = wifiPermissions()
        if (missing(needed)) {
            hotspotPermissions.launch(needed)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val location = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            if (!LocationManagerCompat.isLocationEnabled(location)) {
                message(R.string.hotspot_location)
                runCatching { startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                return
            }
        }
        WalkieTalkie.startHotspot()
    }

    private fun scanQr() {
        scanner.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt(getString(R.string.scan_prompt))
                .setBeepEnabled(false)
                .setOrientationLocked(false),
        )
    }

    private fun wifiPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    /** Android 9 and older join a Wi-Fi without any permission. */
    private fun joinPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) wifiPermissions() else emptyArray()

    private fun missing(permissions: Array<String>) =
        permissions.any { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }

    private fun message(@StringRes id: Int) {
        WalkieTalkie.messages.tryEmit(getString(id))
    }

    companion object {
        const val EXTRA_CHAT = "com.jayveerraj.walkietalkie.OPEN_CHAT"
    }
}
