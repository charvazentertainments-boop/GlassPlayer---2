package com.glass.player

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Full-screen lock screen player: the same carousel + controls as the play screen,
 * without settings / playlist / edit / delete. Swipe up to unlock.
 */
class LockScreenActivity : ComponentActivity() {
    private val vm: PlayerViewModel by viewModels()

    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { finish() }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT)
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        ContextCompat.registerReceiver(
            this, unlocked, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        setContent { LockScreen(vm) { dismissKeyguard() } }
    }

    private fun dismissKeyguard() {
        val km = getSystemService(KeyguardManager::class.java)
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { finish() }
        })
    }

    override fun onResume() {
        super.onResume()
        vm.refreshVolume(false)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            vm.volumeKey(keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        try { unregisterReceiver(unlocked) } catch (e: Exception) { }
        super.onDestroy()
    }
}

@Composable
fun LockScreen(vm: PlayerViewModel, onUnlock: () -> Unit) {
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    val small = remember(vm.cover) { vm.cover?.let { Bitmap.createScaledBitmap(it, 16, 16, true).asImageBitmap() } }
    val bd = remember(small, rootSize) { BackdropInfo(small, rootSize) }
    LaunchedEffect(Unit) { vm.loadSongs() }
    MaterialTheme(colorScheme = darkColorScheme()) {
        CompositionLocalProvider(LocalBackdrop provides bd) {
            Box(
                Modifier.fillMaxSize().background(Color.Black).onSizeChanged { rootSize = it }
                    .pointerInput(Unit) {
                        var acc = 0f
                        detectVerticalDragGestures(
                            onDragStart = { acc = 0f },
                            onDragEnd = { if (acc < -140f) onUnlock(); acc = 0f },
                            onDragCancel = { acc = 0f },
                            onVerticalDrag = { _, dy -> acc += dy }
                        )
                    }
            ) {
                Backdrop(vm.cover)
                BoxWithConstraints(Modifier.fillMaxSize().displayCutoutPadding()) {
                    val m = remember(maxWidth, maxHeight) { Metrics(maxWidth, maxHeight) }
                    CompositionLocalProvider(LocalMetrics provides m) {
                        NowScreen(vm, {}, {}, {})
                        Dock(vm, Screen.NOW, {}, {})
                        Text(
                            "Swipe up to unlock", color = Color.White.copy(0.5f), fontSize = 10.sp,
                            letterSpacing = 1.sp,
                            modifier = Modifier.align(Alignment.TopCenter).offset(y = m.h * 0.85f)
                        )
                    }
                }
            }
        }
    }
}
