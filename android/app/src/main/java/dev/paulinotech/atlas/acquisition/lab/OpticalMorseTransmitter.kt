package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Immutable
data class OpticalMorseUiState(
    val transmitting: Boolean = false,
    val torchOn: Boolean = false,
    val encodedMorse: String = "",
    val status: String = "Optical flash transmitter idle (zero camera permission)",
    val error: String? = null
)

/**
 * Rear LED Flash Optical Morse Code Transmitter using CameraManager.setTorchMode (requires ZERO Camera permission).
 */
class OpticalMorseTransmitter(context: Context) {
    private val camManager = context.applicationContext.getSystemService(CameraManager::class.java)

    private fun findFlashCameraId(): String? {
        val mgr = camManager ?: return null
        return try {
            mgr.cameraIdList.firstOrNull { id ->
                mgr.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: Exception) { null }
    }

    suspend fun transmit(message: String, wpm: Int, onUpdate: (OpticalMorseUiState) -> Unit) {
        val camId = findFlashCameraId() ?: run {
            onUpdate(OpticalMorseUiState(error = "Rear flash LED unavailable"))
            return
        }
        val morse = encodeMorse(message)
        if (morse.isBlank()) {
            onUpdate(OpticalMorseUiState(error = "Enter letters or digits to transmit"))
            return
        }
        val unitMs = (1200L / wpm.coerceIn(5, 25)).coerceAtLeast(45L)
        onUpdate(OpticalMorseUiState(transmitting = true, encodedMorse = morse, status = "Transmitting optical Morse @ $wpm WPM…"))
        try {
            for (ch in morse) {
                when (ch) {
                    '.' -> {
                        setTorch(camId, true)
                        onUpdate(OpticalMorseUiState(true, true, morse, "TX dot (.) @ $wpm WPM"))
                        delay(unitMs)
                        setTorch(camId, false)
                        onUpdate(OpticalMorseUiState(true, false, morse, "TX gap"))
                        delay(unitMs)
                    }
                    '-' -> {
                        setTorch(camId, true)
                        onUpdate(OpticalMorseUiState(true, true, morse, "TX dash (-) @ $wpm WPM"))
                        delay(unitMs * 3)
                        setTorch(camId, false)
                        onUpdate(OpticalMorseUiState(true, false, morse, "TX gap"))
                        delay(unitMs)
                    }
                    ' ' -> delay(unitMs * 2)
                    '/' -> delay(unitMs * 6)
                }
            }
            onUpdate(OpticalMorseUiState(transmitting = false, torchOn = false, encodedMorse = morse, status = "Transmission complete"))
        } catch (cancelled: CancellationException) {
            setTorch(camId, false)
            throw cancelled
        } catch (err: Exception) {
            setTorch(camId, false)
            onUpdate(OpticalMorseUiState(transmitting = false, torchOn = false, encodedMorse = morse, error = err.message ?: err.javaClass.simpleName))
        } finally {
            setTorch(camId, false)
        }
    }

    fun forceOff() {
        findFlashCameraId()?.let { setTorch(it, false) }
    }

    private fun setTorch(cameraId: String, on: Boolean) {
        try { camManager?.setTorchMode(cameraId, on) } catch (_: Exception) {}
    }

    companion object {
        private val MORSE = mapOf(
            'A' to ".-", 'B' to "-...", 'C' to "-.-.", 'D' to "-..", 'E' to ".", 'F' to "..-.",
            'G' to "--.", 'H' to "....", 'I' to "..", 'J' to ".---", 'K' to "-.-", 'L' to ".-..",
            'M' to "--", 'N' to "-.", 'O' to "---", 'P' to ".--.", 'Q' to "--.-", 'R' to ".-.",
            'S' to "...", 'T' to "-", 'U' to "..-", 'V' to "...-", 'W' to ".--", 'X' to "-..-",
            'Y' to "-.--", 'Z' to "--..",
            '0' to "-----", '1' to ".----", '2' to "..---", '3' to "...--", '4' to "....-",
            '5' to ".....", '6' to "-....", '7' to "--...", '8' to "---..", '9' to "----."
        )

        fun encodeMorse(text: String): String =
            text.trim().uppercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" / ") { word ->
                word.mapNotNull { MORSE[it] }.joinToString(" ")
            }
    }
}
