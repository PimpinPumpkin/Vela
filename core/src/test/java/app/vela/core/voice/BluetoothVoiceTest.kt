package app.vela.core.voice

import android.media.AudioDeviceInfo.TYPE_BLE_BROADCAST
import android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
import android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER
import android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
import android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
import android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
import android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
import android.media.AudioDeviceInfo.TYPE_HEARING_AID
import android.media.AudioDeviceInfo.TYPE_USB_HEADSET
import android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES
import android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
import android.media.AudioManager.MODE_IN_CALL
import android.media.AudioManager.MODE_IN_COMMUNICATION
import android.media.AudioManager.MODE_NORMAL
import android.media.AudioManager.MODE_RINGTONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BluetoothVoiceTest {
    private val phone = listOf(TYPE_BUILTIN_EARPIECE, TYPE_BUILTIN_SPEAKER)
    private val car = phone + listOf(TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_SCO)

    private fun out(on: Boolean = false, carUp: Boolean = false, mode: Int = MODE_NORMAL, outputs: List<Int> = car) =
        BluetoothVoice.phoneOutput(on, carUp, mode, outputs)

    @Test fun `the switch on leaves the voice where Android sends it`() {
        assertNull(out(on = true))
        assertNull(out(on = true, outputs = phone))
        assertNull(out(on = true, outputs = car + TYPE_WIRED_HEADPHONES))
    }

    @Test fun `off with a Bluetooth car connected the voice plays on the speaker`() {
        assertEquals(TYPE_BUILTIN_SPEAKER, out())
    }

    @Test fun `every kind of Bluetooth output counts`() {
        for (bt in listOf(TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_SCO, TYPE_HEARING_AID, TYPE_BLE_HEADSET, TYPE_BLE_SPEAKER, TYPE_BLE_BROADCAST)) {
            assertEquals("type $bt", TYPE_BUILTIN_SPEAKER, out(outputs = phone + bt))
        }
    }

    @Test fun `off with nothing over Bluetooth nothing changes`() {
        assertNull(out(outputs = phone))
        assertNull(out(outputs = phone + TYPE_WIRED_HEADPHONES))
        assertNull(out(outputs = phone + TYPE_USB_HEADSET))
    }

    @Test fun `wired headphones plugged in beside Bluetooth take the voice`() {
        assertEquals(TYPE_WIRED_HEADPHONES, out(outputs = car + TYPE_WIRED_HEADPHONES))
        assertEquals(TYPE_WIRED_HEADSET, out(outputs = car + TYPE_WIRED_HEADSET))
        assertEquals(TYPE_USB_HEADSET, out(outputs = car + TYPE_USB_HEADSET))
        assertEquals(TYPE_WIRED_HEADPHONES, out(outputs = car + TYPE_USB_HEADSET + TYPE_WIRED_HEADPHONES))
    }

    @Test fun `the car screen keeps its voice`() {
        assertNull(out(carUp = true))
    }

    @Test fun `a call is left alone and ringing is not a call`() {
        assertNull(out(mode = MODE_IN_CALL))
        assertNull(out(mode = MODE_IN_COMMUNICATION))
        assertEquals(TYPE_BUILTIN_SPEAKER, out(mode = MODE_RINGTONE))
    }

    @Test fun `a device with no speaker and no wired output is left alone`() {
        assertNull(out(outputs = listOf(TYPE_BLUETOOTH_A2DP)))
    }
}
