package org.liaocl.careeyes.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.liaocl.careeyes.R
import org.liaocl.careeyes.appContainer
import org.liaocl.careeyes.engine.TimerMode
import org.liaocl.careeyes.engine.breakGuidePhase
import org.liaocl.careeyes.ui.components.ProgressRing
import org.liaocl.careeyes.ui.einkRefreshIntervalMs
import org.liaocl.careeyes.ui.theme.CareEyesTheme
import org.liaocl.careeyes.ui.theme.LocalEinkMode
import org.liaocl.careeyes.util.AmbientLevel
import org.liaocl.careeyes.util.ambientLevel
import org.liaocl.careeyes.util.openDisplaySettings
import org.liaocl.careeyes.util.readLuxOnce
import kotlin.math.ceil

class BreakActivity : ComponentActivity() {
    companion object {
        const val ACTION_DISMISS = "org.liaocl.careeyes.action.DISMISS_BREAK"
        const val EXTRA_EINK_MODE = "org.liaocl.careeyes.extra.EINK_MODE"
    }

    private var visibilityRegistered = false
    private var breakVisibleRegistered = false

    private val dismissReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_DISMISS) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val eink = intent.getBooleanExtra(EXTRA_EINK_MODE, false)
        if (eink) {
            // The break theme uses a black window background for phones; on e-ink that is a
            // full-screen black flash before Compose draws. Switch it to white before first draw.
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.WHITE))
        }
        enableEdgeToEdge()
        NotificationManagerCompat.from(this).cancel(NotificationHelper.ID_BREAK)
        val breakDuration = appContainer.engine.state.value.breakDurationMs
        if (breakDuration in 1L..60_000L) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        hideSystemBars()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                skipBreak()
            }
        })

        val container = appContainer
        setContent {
            val settings by container.settingsRepository.settings.collectAsStateWithLifecycle()
            CareEyesTheme(settings.copy(einkMode = eink)) {
                val eink = LocalEinkMode.current
                val context = LocalContext.current
                val runtime by container.engine.state.collectAsStateWithLifecycle()
                var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
                // Null until the single sensor read lands; the page then keeps its normal subtitle.
                var ambient by remember { mutableStateOf<AmbientLevel?>(null) }
                val lifecycleOwner = LocalLifecycleOwner.current

                LaunchedEffect(runtime.mode, runtime.deadlineElapsedMs, lifecycleOwner, eink) {
                    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        while (isActive) {
                            now = SystemClock.elapsedRealtime()
                            val interval = if (eink) {
                                einkRefreshIntervalMs(TimerMode.BREAK, runtime.remainingAt(now))
                            } else {
                                1_000L
                            }
                            if (interval <= 0L) break
                            delay(interval)
                        }
                    }
                }

                if (runtime.mode != TimerMode.BREAK) {
                    LaunchedEffect(runtime.mode) { finish() }
                    return@CareEyesTheme
                }

                val remaining = runtime.remainingAt(now)
                val seconds = ceil(remaining / 1000.0).toInt().coerceAtLeast(0)
                val progress = 1f - runtime.progressAt(now)
                // E-ink must not rotate text: keep the first guidance line for the whole break.
                val guidePhase = if (eink) 0 else breakGuidePhase(runtime.breakDurationMs - remaining)

                // One sensor read per break page: registered, first value or 500 ms, unregistered.
                // E-ink never touches the sensor. The switch is read from storage because the
                // collected StateFlow starts at the default and would bypass a user who turned it off.
                LaunchedEffect(Unit) {
                    if (!eink && container.settingsRepository.load().ambientTips) {
                        ambient = ambientLevel(readLuxOnce(context))
                    }
                }

                BreakContent(
                    presetName = runtime.presetName,
                    seconds = seconds,
                    progress = progress,
                    timedPauseMinutes = settings.timedPauseMinutes,
                    guidePhase = guidePhase,
                    ambientLevel = ambient,
                    onOpenDisplaySettings = { openDisplaySettings(context) },
                    onPauseTimed = { pauseBreak(settings.timedPauseMinutes) },
                    onPauseIndefinite = { pauseBreak(null) },
                    onSkip = ::skipBreak,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppVisibility.onScreenStarted()
        visibilityRegistered = true
        if (appContainer.engine.state.value.mode != TimerMode.BREAK) {
            finish()
            return
        }
        AppVisibility.onBreakStarted()
        breakVisibleRegistered = true
        ContextCompat.registerReceiver(
            this,
            dismissReceiver,
            IntentFilter(ACTION_DISMISS),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStop() {
        runCatching { unregisterReceiver(dismissReceiver) }
        if (breakVisibleRegistered) {
            breakVisibleRegistered = false
            AppVisibility.onBreakStopped()
        }
        if (visibilityRegistered) {
            visibilityRegistered = false
            AppVisibility.onScreenStopped()
        }
        super.onStop()
    }

    private fun skipBreak() {
        EyeCareService.start(this, EyeCareService.ACTION_SKIP_BREAK)
        finish()
    }

    private fun pauseBreak(minutes: Int?) {
        EyeCareService.start(
            this,
            EyeCareService.ACTION_PAUSE,
            pauseMinutes = minutes,
            skipBreak = true,
        )
        finish()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

@Composable
private fun BreakContent(
    presetName: String,
    seconds: Int,
    progress: Float,
    timedPauseMinutes: Int,
    guidePhase: Int,
    ambientLevel: AmbientLevel?,
    onOpenDisplaySettings: () -> Unit,
    onPauseTimed: () -> Unit,
    onPauseIndefinite: () -> Unit,
    onSkip: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val eink = LocalEinkMode.current
    val background = if (eink) {
        Modifier.background(colorScheme.background)
    } else {
        Modifier.background(
            Brush.verticalGradient(
                listOf(
                    colorScheme.primaryContainer,
                    colorScheme.background,
                    colorScheme.surface,
                ),
            ),
        )
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(background)
            .padding(horizontal = 32.dp, vertical = if (eink) 24.dp else 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.labelLarge,
                color = colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = presetName,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(if (eink) 12.dp else 28.dp))
            ProgressRing(
                progress = progress.coerceIn(0f, 1f),
                strokeWidth = 12.dp,
                ringSize = if (eink) 180.dp else 248.dp,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = seconds.toString(),
                        fontSize = if (eink) 56.sp else 72.sp,
                        fontWeight = if (eink) FontWeight.SemiBold else FontWeight.Light,
                        color = colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.break_seconds_unit),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(if (eink) 20.dp else 32.dp))
            Text(
                text = stringResource(R.string.break_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            if (!eink) {
                Spacer(Modifier.height(10.dp))
                // The ambient hint only replaces the subtitle; ring, guidance and buttons stay.
                Text(
                    text = stringResource(
                        when (ambientLevel) {
                            AmbientLevel.DARK -> R.string.break_ambient_dark
                            AmbientLevel.DIM -> R.string.break_ambient_dim
                            else -> R.string.break_subtitle
                        },
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (ambientLevel == AmbientLevel.DARK || ambientLevel == AmbientLevel.DIM) {
                    TextButton(onClick = onOpenDisplaySettings) {
                        Text(stringResource(R.string.break_open_display))
                    }
                }
            }
            Spacer(Modifier.height(if (eink) 12.dp else 20.dp))
            if (!eink) {
                Text(
                    text = stringResource(R.string.break_guide_title),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.primary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
            }
            Text(
                text = stringResource(
                    when (guidePhase) {
                        0 -> R.string.break_guide_far
                        1 -> R.string.break_guide_blink
                        2 -> R.string.break_guide_roll
                        else -> R.string.break_guide_breathe
                    },
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(if (eink) 16.dp else 36.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onPauseTimed,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        Icons.Rounded.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.break_pause_timed, timedPauseMinutes),
                        textAlign = TextAlign.Center,
                    )
                }
                OutlinedButton(
                    onClick = onPauseIndefinite,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(R.string.break_pause_indefinite),
                        textAlign = TextAlign.Center,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onSkip) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.break_skip))
            }
            if (!eink) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.break_next_auto),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
