package app.voxa.assistant

import android.app.Application
import app.voxa.assistant.assistant.AssistantController

class VoxaApp : Application() {
    lateinit var controller: AssistantController
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        controller = AssistantController(applicationContext)
    }

    companion object {
        @Volatile
        lateinit var instance: VoxaApp
            private set
    }
}
