package com.opensource.i2pradio.ui.trial

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.delay

/**
 * The dial and the player round it with invented stations, to find out whether people can turn it.
 *
 * adb shell am start -n com.opensource.i2pradio.test/com.opensource.i2pradio.ui.trial.DialTrialActivity
 *   --ei count 5|38|200 --ei station 1.. --es phase playing|connecting|stopped|blocked|i2p_down|nothing
 *   --ez dark true --ez hint false --ez hold true (hold: stay connecting, keep the question)
 */
class DialTrialActivity : ComponentActivity() {
    /** The counts are what the trial is for, so they outlive a new font size or window. */
    class Kept : ViewModel() {
        var player: TrialPlayer? = null
    }

    private val kept by viewModels<Kept>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val count = intent.getIntExtra("count", 38)
        val phase = intent.getStringExtra("phase")
            ?.let { name -> TrialPhase.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }
            ?: TrialPhase.PLAYING
        val start = intent.getIntExtra("station", 2) - 1
        val hold = intent.getBooleanExtra("hold", false)
        val prefs = getSharedPreferences("dial_trial", Context.MODE_PRIVATE)
        val player = kept.player ?: TrialPlayer(count, start, phase).also { kept.player = it }
        setContent {
            var dark by rememberSaveable { mutableStateOf(intent.getBooleanExtra("dark", false)) }
            var hint by rememberSaveable {
                mutableStateOf(intent.getBooleanExtra("hint", true) && !prefs.getBoolean(TURNED, false))
            }
            LaunchedEffect(dark) {
                val none = android.graphics.Color.TRANSPARENT
                val style = if (dark) SystemBarStyle.dark(none) else SystemBarStyle.light(none, none)
                enableEdgeToEdge(style, style)
            }
            if (!hold) {
                LaunchedEffect(player.phase, player.index) {
                    if (player.phase == TrialPhase.CONNECTING) {
                        delay(900)
                        player.connected()
                    }
                }
            }
            BackHandler(player.pending != null) { player.dropPending() }
            TrialScreen(
                player, dark, hint,
                onTurned = {
                    hint = false
                    prefs.edit().putBoolean(TURNED, true).apply()
                },
                onDark = { dark = !dark },
                onClose = ::finish,
                limited = !hold
            )
        }
    }

    private companion object {
        const val TURNED = "turned"
    }
}
