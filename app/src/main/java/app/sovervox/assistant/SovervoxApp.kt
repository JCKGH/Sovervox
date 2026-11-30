package app.sovervox.assistant

import android.app.Application
import app.sovervox.assistant.assistant.AssistantController

class SovervoxApp : Application() {
    lateinit var controller: AssistantController
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        controller = AssistantController(applicationContext)
        if (app.sovervox.assistant.config.ConfigStore.load(applicationContext).keepChatHistory) {
            runCatching { app.sovervox.assistant.system.ChatHistoryStore.prune(applicationContext) }
        }
    }

    companion object {
        @Volatile
        lateinit var instance: SovervoxApp
            private set
    }
}
