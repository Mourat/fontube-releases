package app.phonetube

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.provider.Settings
import android.view.OrientationEventListener

/**
 * The pages stay upright. An open wide video turns with the phone, and the page then shows it in full screen.
 * The fullscreen button turns the screen at once, although the phone is still held the other way:
 * the sensor gets its say back when the user has turned the phone too.
 */
class Turning(private val activity: Activity) : OrientationEventListener(activity) {
    private var fullscreen = false
    private var wanted: Int? = null

    var videoOpen = false
        set(value) { field = value; update() }
    var wide = false
        set(value) { if (field != value) { field = value; update() } }

    private val isSideways get() = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val sensorAllowed get() = Settings.System.getInt(activity.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1

    fun onFullscreen(on: Boolean) {
        fullscreen = on
        if (on && wide && !isSideways) hold(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        else if (!on && isSideways) hold(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
        else if (!on) release()
    }

    override fun onOrientationChanged(degrees: Int) {
        val held = when (degrees) {
            in 60..120, in 240..300 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            in 0..30, in 330..359 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> return
        }
        if (held == wanted && sensorAllowed) release()
    }

    private fun hold(orientation: Int) {
        wanted = orientation
        activity.requestedOrientation = orientation
        enable()
    }

    private fun release() {
        wanted = null
        disable()
        update()
    }

    private fun update() {
        if (wanted != null) return
        val turns = wide && (videoOpen || fullscreen) && sensorAllowed
        activity.requestedOrientation = if (turns) ActivityInfo.SCREEN_ORIENTATION_USER else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
}
