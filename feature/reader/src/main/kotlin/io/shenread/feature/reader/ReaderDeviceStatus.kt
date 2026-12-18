package io.shenread.feature.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Date

internal data class ReaderDeviceStatus(val time: String, val battery: Int?, val charging: Boolean)

internal fun readerDeviceStatus(
    context: Context,
    battery: Intent?,
    old: ReaderDeviceStatus? = null,
): ReaderDeviceStatus {
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    val state = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    return ReaderDeviceStatus(
        DateFormat.getTimeFormat(context).format(Date()),
        if (level >= 0 &&
            scale > 0
        ) {
            ((level.toLong() * PERCENT) / scale).toInt().coerceIn(0, PERCENT)
        } else {
            old?.battery
        },
        if (battery !=
            null
        ) {
            state == BatteryManager.BATTERY_STATUS_CHARGING || state == BatteryManager.BATTERY_STATUS_FULL
        } else {
            old?.charging ==
                true
        },
    )
}

/** No polling: system ticks and sticky battery broadcasts, observed only while visible/resumed. */
@Composable
internal fun ReaderTimeBattery(color: Color) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var status by remember(context) { mutableStateOf(readerDeviceStatus(context, null)) }
    DisposableEffect(context, owner) {
        var registered = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                status =
                    readerDeviceStatus(context, intent.takeIf { it.action == Intent.ACTION_BATTERY_CHANGED }, status)
            }
        }
        fun start() {
            if (registered) return
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            val sticky = ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            status = readerDeviceStatus(context, sticky, status)
            registered = true
        }
        fun stop() {
            if (registered) {
                context.unregisterReceiver(receiver)
                registered = false
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) start()
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) stop()
        }
        owner.lifecycle.addObserver(observer)
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) start()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            stop()
        }
    }
    Row(
        Modifier.testTag("reader-time-battery"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BatteryIndicator(status, color)
        Text(
            status.time,
            color = color,
            style = MaterialTheme.typography.labelSmall.copy(
                lineHeight = 14.sp,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun BatteryIndicator(status: ReaderDeviceStatus, color: Color) {
    val description = status.battery?.let { "电量 $it%" } ?: "电量未知"
    Canvas(
        Modifier.size(19.dp, 10.dp).semantics {
            contentDescription =
                description + if (status.charging) "，充电中" else ""
        },
    ) {
        val line = 1.dp.toPx()
        val body = size.width - 2.dp.toPx()
        drawRoundRect(
            color,
            topLeft = Offset(line / 2, line / 2),
            size = Size(body - line, size.height - line),
            cornerRadius = CornerRadius(line),
            style = Stroke(line),
        )
        drawRect(color, topLeft = Offset(body, size.height / 3), size = Size(line, size.height / 3))
        val fill = (status.battery ?: 0) / PERCENT.toFloat()
        val inset = 2.dp.toPx()
        drawRect(
            color,
            topLeft = Offset(inset, inset),
            size = Size(
                ((body - inset * 2) * fill).coerceAtLeast(0f),
                (
                    size.height -
                        inset * 2
                    ).coerceAtLeast(0f),
            ),
        )
    }
}

private const val PERCENT = 100
