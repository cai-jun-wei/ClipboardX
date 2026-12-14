package com.clipboardx.sync.vault

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import com.clipboardx.sync.App
import com.clipboardx.sync.I18n
import kotlinx.coroutines.runBlocking

/** Username / password fields found in another app's window. */
data class LoginFields(
    val username: AutofillId?,
    val password: AutofillId?,
    val webDomain: String?,
    val packageName: String,
    val usernameValue: String? = null,
    val passwordValue: String? = null,
) {
    val ids: List<AutofillId> get() = listOfNotNull(username, password)
}

object AutofillParser {
    private val userWords = listOf("user", "email", "e-mail", "login", "account", "phone", "mobile", "账号", "帐号", "用户名", "手机", "邮箱")
    private val passWords = listOf("pass", "pwd", "密码")

    fun parse(structure: AssistStructure): LoginFields {
        val texts = mutableListOf<AssistStructure.ViewNode>()
        var web: String? = null
        fun walk(n: AssistStructure.ViewNode) {
            if (web == null && !n.webDomain.isNullOrBlank()) web = n.webDomain
            if (n.autofillId != null && n.autofillType == View.AUTOFILL_TYPE_TEXT && n.visibility == View.VISIBLE) texts.add(n)
            for (i in 0 until n.childCount) walk(n.getChildAt(i))
        }
        for (i in 0 until structure.windowNodeCount) walk(structure.getWindowNodeAt(i).rootViewNode)

        val pass = texts.firstOrNull { isPassword(it) }
        var user = texts.firstOrNull { it !== pass && isUsername(it) }
        if (user == null && pass != null) {
            val idx = texts.indexOf(pass)
            user = texts.take(idx).lastOrNull { !isPassword(it) }
        }
        return LoginFields(
            username = user?.autofillId,
            password = pass?.autofillId,
            webDomain = web,
            packageName = structure.activityComponent?.packageName ?: "",
            usernameValue = user?.autofillValue?.takeIf { it.isText }?.textValue?.toString(),
            passwordValue = pass?.autofillValue?.takeIf { it.isText }?.textValue?.toString(),
        )
    }

    private fun words(n: AssistStructure.ViewNode): String = listOfNotNull(
        n.idEntry, n.hint, n.contentDescription?.toString(),
        n.htmlInfo?.attributes?.joinToString(" ") { "${it.first}=${it.second}" },
    ).joinToString(" ").lowercase()

    private fun isPassword(n: AssistStructure.ViewNode): Boolean {
        val hints = n.autofillHints.orEmpty().map { it.lowercase() }
        if (hints.any { it.contains("password") }) return true
        val cls = n.inputType and InputType.TYPE_MASK_CLASS
        val variation = n.inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        ) return true
        if (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true
        val w = words(n)
        return w.contains("type=password") || passWords.any { w.contains(it) }
    }

    private fun isUsername(n: AssistStructure.ViewNode): Boolean {
        val hints = n.autofillHints.orEmpty().map { it.lowercase() }
        if (hints.any { it.contains("username") || it.contains("email") || it.contains("phone") }) return true
        val variation = n.inputType and InputType.TYPE_MASK_VARIATION
        if ((n.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
        ) return true
        val w = words(n)
        return userWords.any { w.contains(it) }
    }

    private fun host(raw: String): String =
        raw.trim().lowercase().removePrefix("https://").removePrefix("http://").substringBefore('/').removePrefix("www.")

    /** Entries for this app/site first; when none match, every entry (at most 8) so the user can still pick. */
    fun match(items: List<VaultItem>, f: LoginFields): List<VaultItem> {
        val domain = f.webDomain?.let { host(it) }
        val pkg = f.packageName.lowercase()
        val pkgParts = pkg.split('.').filter { it.length > 2 && it !in setOf("com", "org", "net", "android", "app", "www") }
        val matched = items.filter { e ->
            val u = host(e.url)
            val t = e.title.lowercase()
            (domain != null && u.isNotEmpty() && (domain == u || domain.endsWith(".$u") || u.endsWith(".$domain"))) ||
                (u.isNotEmpty() && u == pkg) ||
                (domain == null && pkgParts.any { p -> t.contains(p) || u.contains(p) }) ||
                (domain != null && t.isNotEmpty() && domain.contains(t.replace(" ", "")))
        }
        return matched.ifEmpty { items.take(8) }
    }

    @Suppress("DEPRECATION")
    fun buildResponse(context: Context, items: List<VaultItem>, f: LoginFields, withSave: Boolean): FillResponse? {
        if (f.ids.isEmpty()) return null
        val b = FillResponse.Builder()
        for (e in match(items, f)) {
            val pres = presentation(context, e.title, e.username)
            val ds = Dataset.Builder(pres)
            f.username?.let { ds.setValue(it, AutofillValue.forText(e.username), pres) }
            f.password?.let { ds.setValue(it, AutofillValue.forText(e.password), pres) }
            b.addDataset(ds.build())
        }
        if (withSave) saveInfo(f)?.let { b.setSaveInfo(it) }
        return b.build()
    }

    fun saveInfo(f: LoginFields): SaveInfo? {
        val pass = f.password ?: return null
        val type = SaveInfo.SAVE_DATA_TYPE_PASSWORD or (if (f.username != null) SaveInfo.SAVE_DATA_TYPE_USERNAME else 0)
        val required = listOfNotNull(f.username, pass).toTypedArray()
        return SaveInfo.Builder(type, required).build()
    }

    fun presentation(context: Context, title: String, sub: String?): RemoteViews =
        RemoteViews(context.packageName, android.R.layout.simple_list_item_1).apply {
            setTextViewText(android.R.id.text1, if (sub.isNullOrBlank()) title else "$title · $sub")
        }
}

/**
 * Android Autofill service that fills vault credentials into other apps and browsers — the
 * replacement for the desktop's "type username, Tab, password, Enter". When the vault is
 * locked the response asks for authentication first ([AutofillAuthActivity]).
 */
class VaultAutofillService : AutofillService() {
    override fun onCreate() {
        super.onCreate()
        App.init(this)
    }

    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        val structure = request.fillContexts.lastOrNull()?.structure ?: return callback.onSuccess(null)
        val fields = AutofillParser.parse(structure)
        if (fields.ids.isEmpty() || fields.packageName == packageName) return callback.onSuccess(null)
        val vault = App.vault
        if (vault.isUnlocked()) {
            val items = runBlocking { vault.all() }
            callback.onSuccess(AutofillParser.buildResponse(this, items, fields, withSave = true))
            return
        }
        val intent = Intent(this, AutofillAuthActivity::class.java)
        val sender = PendingIntent.getActivity(
            this, 1001, intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE,
        ).intentSender
        val response = FillResponse.Builder()
            .setAuthentication(fields.ids.toTypedArray(), sender, AutofillParser.presentation(this, I18n.t("vault.autofill_locked"), null))
        AutofillParser.saveInfo(fields)?.let { response.setSaveInfo(it) }
        callback.onSuccess(response.build())
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        val structure = request.fillContexts.lastOrNull()?.structure ?: return callback.onSuccess()
        val f = AutofillParser.parse(structure)
        val pass = f.passwordValue
        if (pass.isNullOrEmpty()) return callback.onSuccess()
        val user = f.usernameValue.orEmpty()
        val title = f.webDomain ?: runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(f.packageName, 0)).toString()
        }.getOrDefault(f.packageName)
        runBlocking {
            val vault = App.vault
            val existing = vault.all().firstOrNull { it.title == title && it.username == user }
            vault.save(
                (existing ?: VaultItem(0, title, user, pass, f.webDomain ?: f.packageName, "", false, 0)).copy(password = pass),
            )
        }
        callback.onSuccess()
    }
}
