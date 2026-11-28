package app.voxa.assistant.voice

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Minimal RecognitionService required by Android's AssistantRoleBehavior & VoiceInteractionManagerService
 * so Android qualifies VoxaVoiceInteractionService as a real, persistent system VoiceInteractionService.
 */
class VoxaRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onCancel(listener: Callback?) = Unit

    override fun onStopListening(listener: Callback?) {
        runCatching { listener?.endOfSpeech() }
    }
}
