package com.clipboardx.sync.vault

import android.app.assist.AssistStructure
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.autofill.AutofillManager
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.clipboardx.sync.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Unlocks the vault for an autofill request, then returns the datasets to the system. */
class AutofillAuthActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.init(this)
        val structure: AssistStructure? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE, AssistStructure::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE)
        }
        if (structure == null) {
            finish()
            return
        }
        VaultAuth.unlock(this) { ok ->
            if (!ok) {
                setResult(RESULT_CANCELED)
                finish()
                return@unlock
            }
            lifecycleScope.launch {
                val fields = AutofillParser.parse(structure)
                val items = withContext(Dispatchers.IO) { App.vault.all() }
                val response = AutofillParser.buildResponse(this@AutofillAuthActivity, items, fields, withSave = false)
                setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, response))
                finish()
            }
        }
    }
}
