package com.gabrii.spool8

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.gabrii.spool8.service.SpoolService
import com.gabrii.spool8.ui.SpoolApp
import com.gabrii.spool8.ui.SpoolAppState

class MainActivity : ComponentActivity() {

    private var boundService by mutableStateOf<SpoolService?>(null)
    private var isBound = false
    private val app = SpoolAppState()
    private var hasBtPermissions by mutableStateOf(false)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val local = (service as? SpoolService.LocalBinder)?.service ?: return
            boundService = local
            isBound = true
            local.session.setUiVisible(true)
            if (hasBtPermissions && !local.session.isBridgeStopped()) {
                local.ensureForegroundStarted()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
            isBound = false
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasBtPermissions = checkBluetoothPermissions()
        if (hasBtPermissions) {
            if (boundService?.session?.isBridgeStopped() != true) {
                startBridgeService(restart = false)
                boundService?.ensureForegroundStarted()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        configureImmersiveBars()

        hasBtPermissions = checkBluetoothPermissions()
        if (!hasBtPermissions) {
            requestRequiredPermissions()
        } else {
            startBridgeService(restart = false)
        }

        setContent {
            SpoolApp(
                svc = boundService?.session,
                app = app,
                hasBtPermissions = hasBtPermissions,
                onRequestPermissions = ::requestRequiredPermissions,
                onStartBridge = ::startOrRestartBridgeFromUi,
                onStopBridge = { boundService?.stopBridgeAndService() },
                onLightGround = ::colorBars,
                onKeepScreenOn = { on ->
                    if (on) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                },
                hub = (application as SpoolApplication).parts.hub,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        hasBtPermissions = checkBluetoothPermissions()
        bindToBridgeService()
        boundService?.session?.setUiVisible(true)
    }

    override fun onStop() {
        boundService?.session?.setUiVisible(false)
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
            boundService = null
        }
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            configureImmersiveBars()
        }
    }

    private fun configureImmersiveBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    /** The system's icons, for when a swipe brings its bars: dark on a light theme. */
    private fun colorBars(isLight: Boolean) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = isLight
            isAppearanceLightNavigationBars = isLight
        }
    }

    private fun startOrRestartBridgeFromUi() {
        startBridgeService(restart = true)
        bindToBridgeService()
        boundService?.session?.startOrRestartBridge()
    }

    private fun startBridgeService(restart: Boolean) {
        val intent = if (restart) {
            SpoolService.restartBridgeIntent(this)
        } else {
            SpoolService.startServiceIntent(this)
        }
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) {
            startService(intent)
        }
    }

    private fun bindToBridgeService() {
        if (isBound) return
        val intent = Intent(this, SpoolService::class.java)
        bindService(intent, serviceConnection, BIND_AUTO_CREATE)
    }

    private fun checkBluetoothPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestRequiredPermissions() {
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(perms.toTypedArray())
    }
}
