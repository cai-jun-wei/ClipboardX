package com.clipboardx.sync

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.clipboardx.sync.data.ClipDatabase
import com.clipboardx.sync.data.HistoryRepository
import com.clipboardx.sync.vault.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        init(this)
    }

    @SuppressLint("StaticFieldLeak")
    companion object {
        lateinit var ctx: Context
            private set
        lateinit var prefs: Prefs
            private set
        lateinit var db: ClipDatabase
            private set
        lateinit var history: HistoryRepository
            private set
        lateinit var vault: VaultRepository
            private set

        /** Long-lived scope for work that must outlive a screen (captures, sync ingestion). */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val main = Handler(Looper.getMainLooper())
        private var initialized = false

        @Synchronized
        fun init(context: Context) {
            if (initialized) return
            ctx = context.applicationContext
            prefs = Prefs(ctx)
            I18n.apply(prefs.locale)
            db = ClipDatabase.open(ctx)
            history = HistoryRepository(ctx, db)
            vault = VaultRepository(db.vault(), prefs)
            SyncRepository.init(ctx)
            com.clipboardx.sync.ime.ImeBridge.init(ctx)
            initialized = true
            scope.launch { runCatching { history.prune(prefs.retention) } }
        }

        fun toast(msg: String) {
            main.post { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
        }
    }
}
