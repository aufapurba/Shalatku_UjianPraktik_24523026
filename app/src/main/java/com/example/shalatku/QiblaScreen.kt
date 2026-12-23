package com.example.shalatku

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.shalatku.ui.theme.ShalatkuTheme
import com.example.shalatku.ui.theme.UiiBlue
import com.example.shalatku.ui.theme.UiiGold
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.roundToInt

/**
 * @author      masjohncook
 * @status      Development
 *
 * Own bottom-nav tab (feature request: "Kiblah should have a compass image... own menu
 * in the bottom"). [direction] is the Qibla bearing in degrees from true North, loaded
 * once via AlAdhan's free Qibla API (see PrayerRepository.getQiblaDirection) -- it does
 * not change as the phone moves, only as the phone *rotates*, which [rememberDeviceHeading]
 * tracks live from the device's rotation-vector sensor.
 *
 * How the needle math works: the whole compass face (the N/E/S/W labels and the Qibla
 * arrow, which is drawn at a FIXED angle of [direction] on that face) is rotated by
 * `-heading` degrees. That single rotation is what keeps N pointing at true north and
 * the arrow pointing at the real Qibla bearing in physical space as the user turns the
 * phone, without the arrow's own angle ever needing to be recomputed per frame.
 */
@Composable
fun QiblaScreen(
    direction: Double?,
    modifier: Modifier = Modifier,
    errorMessage: String? = null,
    onRetry: () -> Unit = {}
) {
    val heading = rememberDeviceHeading()
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Qibla Finder", style = MaterialTheme.typography.headlineMedium)
        Text(
            when {
                direction != null -> "${direction.roundToInt()}\u00B0 from true North"
                errorMessage != null -> "Direction unavailable"
                else -> "Loading direction..."
            },
            style = MaterialTheme.typography.bodyLarge
        )
        if (direction == null && errorMessage != null) {
            Text(errorMessage, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onRetry) { Text("Retry") }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            CompassFace(qiblaDirection = direction, deviceHeading = heading)
        }
        Text(
            "Hold the phone flat. The arrow points toward the Qibla once the compass " +
                "sensor has a reading.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

/**
 * Draws the compass face: N/E/S/W labels and the Qibla arrow, rotated as a whole
 * by `-deviceHeading` so it stays earth-fixed as the phone turns.
 *
 * @param qiblaDirection Qibla bearing in degrees from true North, or null while unknown
 * (no arrow is drawn, so the compass never points somewhere wrong).
 * @param deviceHeading current device heading in degrees from magnetic North.
 */
@Composable
private fun CompassFace(qiblaDirection: Double?, deviceHeading: Float, modifier: Modifier = Modifier) {
    val textMeasurer = rememberTextMeasurer()
    Box(modifier.size(260.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().rotate(-deviceHeading)) {
            val radius = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)


            fun pointAt(degrees: Double, distance: Float): Offset {
                val rad = Math.toRadians(degrees - 90.0)
                return Offset(
                    center.x + distance * cos(rad).toFloat(),
                    center.y + distance * sin(rad).toFloat()
                )
            }


            drawCircle(color = Color(0xFFF4F6FA), radius = radius, center = center)
            drawCircle(color = UiiBlue, radius = radius, center = center, style = Stroke(width = 3.dp.toPx()))


            for (angle in 0 until 360 step 30) {
                if (angle % 90 != 0) {
                    drawLine(
                        color = Color.Gray,
                        start = pointAt(angle.toDouble(), radius - 10.dp.toPx()),
                        end = pointAt(angle.toDouble(), radius - 3.dp.toPx()),
                        strokeWidth = 2.dp.toPx()
                    )
                }
            }

            listOf("N" to 0.0, "E" to 90.0, "S" to 180.0, "W" to 270.0).forEach { (label, angle) ->
                val layout = textMeasurer.measure(
                    label,
                    TextStyle(color = Color(0xFF1B1B1F), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                )
                val position = pointAt(angle, radius - 24.dp.toPx())
                drawText(
                    textLayoutResult = layout,
                    topLeft = Offset(position.x - layout.size.width / 2f, position.y - layout.size.height / 2f)
                )
            }

            if (qiblaDirection != null) {
                val tip = pointAt(qiblaDirection, radius - 44.dp.toPx())
                val neck = pointAt(qiblaDirection, radius - 64.dp.toPx())
                drawLine(
                    color = UiiBlue, start = center, end = neck,
                    strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round
                )
                // Triangle arrowhead: the base is perpendicular to the shaft.
                val rad = Math.toRadians(qiblaDirection - 90.0)
                val half = 11.dp.toPx()
                val dx = (-sin(rad)).toFloat() * half
                val dy = cos(rad).toFloat() * half
                val head = Path().apply {
                    moveTo(tip.x, tip.y)
                    lineTo(neck.x + dx, neck.y + dy)
                    lineTo(neck.x - dx, neck.y - dy)
                    close()
                }
                drawPath(head, color = UiiBlue)
            }
            drawCircle(color = UiiGold, radius = 7.dp.toPx(), center = center)
        }
    }
}

/** Live device heading (0-360, degrees from magnetic North) from the rotation-vector sensor. */
@Composable
private fun rememberDeviceHeading(): Float {
    val context = LocalContext.current
    var heading by remember { mutableFloatStateOf(0f) }
    DisposableEffect(context) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val rotationMatrix = FloatArray(9)
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                val orientation = FloatArray(3)
                SensorManager.getOrientation(rotationMatrix, orientation)
                val degrees = Math.toDegrees(orientation[0].toDouble()).toFloat()
                heading = (degrees + 360f) % 360f
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (rotationSensor != null) {
            sensorManager.registerListener(listener, rotationSensor, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose { sensorManager.unregisterListener(listener) }
    }
    return heading
}


@Preview(showBackground = true)
@Composable
fun QiblaScreenPreview() {
    ShalatkuTheme {
        QiblaScreen(direction = 295.4)
    }
}
