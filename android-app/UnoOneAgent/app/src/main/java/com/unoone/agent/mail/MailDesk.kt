package com.unoone.agent.mail

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import com.unoone.agent.life.QuickAnswers
import com.unoone.agent.privacy.OfflineOnly
import com.unoone.agent.storage.cache.KeystorePassphraseCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/**
 * The mail desk on the phone: keeps the owner's mail accounts (several are fine), and answers "check my mail" and
 * "any mail from Rahul" by reading the inbox directly from the mail service.
 *
 * The password is stored encrypted with a key that lives in the Android Keystore and
 * cannot be copied off it. It is used only to sign in to the server shown on the Mail account
 * screen, over an encrypted connection whose certificate is checked against that server's name.
 * It is never written to a log, a notification, the conversation or the vault.
 */
class MailDesk(context: Context) {
    private val context = context.applicationContext
    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** A key of its own, usable while the phone is locked, so a morning check can run before the phone is picked up. */
    private val cipher = KeystorePassphraseCipher(KEY_ALIAS)

    data class Account(val address: String, val host: String, val port: Int)

    /** Every connected address, in the order they were added. Several Gmail addresses, a Zoho one, a work one: each is its own entry. */
    fun accounts(): List<Account> = prefs.getString(K_LIST, "").orEmpty().split('\n').filter { it.isNotBlank() }.mapNotNull { address ->
        val host = prefs.getString("$K_HOST|$address", null) ?: return@mapNotNull null
        Account(address, host, prefs.getInt("$K_PORT|$address", 993))
    }

    private fun password(address: String): String? = try {
        prefs.getString("$K_SECRET|$address", null)?.let { String(cipher.decrypt(Base64.decode(it, Base64.NO_WRAP)), Charsets.UTF_8) }
    } catch (e: Exception) { Log.w(TAG, "a saved password could not be unlocked: ${e.javaClass.simpleName}"); null }

    /** What the Mail account screen shows after "Save and test". [saved] false = nothing was stored. */
    data class Outcome(val saved: Boolean, val text: String)

    /**
     * Signs in once to prove the address and password work, and stores them only if they do.
     * A wrong password is therefore never kept, and what is kept is known to have worked.
     */
    suspend fun connect(address: String, password: String, server: MailProviders.Server): Outcome = withContext(Dispatchers.IO) {
        val user = address.trim()
        val secret = MailProviders.signInSecret(user, password)
        if (!MailProviders.isAddress(user) || !MailReader.sendable(user)) return@withContext Outcome(false, "That does not look like an email address.")
        if (!server.works) return@withContext Outcome(false, server.note)
        val key = user.lowercase(java.util.Locale.ROOT)
        if (accounts().none { it.address == key } && accounts().size >= MAX_ACCOUNTS) {
            return@withContext Outcome(false, "$MAX_ACCOUNTS addresses are connected already. Remove one first.")
        }
        if (!MailReader.sendable(secret)) return@withContext Outcome(false, "That password has letters a mail server cannot take here (or is empty). An app password is plain letters.")
        if (OfflineOnly.isOn(context)) return@withContext Outcome(false, "Offline only is on, so I did not contact the mail service. Turn it off to connect, then turn it on again if you wish.")
        if (!online()) return@withContext Outcome(false, MailAsk.NO_NET)
        when (val result = MailReader.checkInbox(server.host, server.port, user, secret)) {
            is MailReader.Result.Read -> try {
                val blob = Base64.encodeToString(cipher.encrypt(secret.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
                val list = (accounts().map { it.address }.filter { it != key } + key).joinToString("\n")
                prefs.edit { putString(K_LIST, list); putString("$K_HOST|$key", server.host); putInt("$K_PORT|$key", server.port); putString("$K_SECRET|$key", blob) }
                Log.i(TAG, "account connected: host=${server.host} accounts=${accounts().size}")
                Outcome(true, "Connected to ${server.name}. I opened your inbox read-only. Say \"check my mail\" any time.")
            } catch (e: Exception) {
                Log.w(TAG, "could not store the password: ${e.javaClass.simpleName}")
                Outcome(false, "The sign-in worked, but this phone would not let me store the password safely, so nothing was saved.")
            }
            is MailReader.Result.Refused -> Outcome(false, "${server.name} refused the sign-in. ${result.hint} ${server.note}".replace(Regex("\\s+"), " ").trim() + " Nothing was saved.")
            MailReader.Result.Unreachable -> Outcome(false, "I could not reach ${server.host}. Check the internet connection and the server name. Nothing was saved.")
            MailReader.Result.Busy -> Outcome(false, "${server.name} would not let me in just now (busy, or too many connections). The password was not judged. Try again in a few minutes. Nothing was saved.")
            MailReader.Result.BadCertificate -> Outcome(false, "${server.host} showed a security certificate that is not for that name, so I did not send your password. Check the server name. Nothing was saved.")
            MailReader.Result.Unreadable -> Outcome(false, "${server.host} answered, but UnoOne could not verify read-only inbox access. Nothing was saved.")
        }
    }

    /** Removes one address and its stored password from this phone. Nothing changes at the mail service. */
    fun disconnect(address: String) {
        val list = accounts().map { it.address }.filter { it != address }.joinToString("\n")
        prefs.edit { putString(K_LIST, list); remove("$K_HOST|$address"); remove("$K_PORT|$address"); remove("$K_SECRET|$address") }
        Log.i(TAG, "account removed; left=${accounts().size}")
    }

    /** Explicit, per-account foreground selection. No body or attachment is handed to a client. */
    internal suspend fun recentForReview(account: Account): List<MailItem>? = withContext(Dispatchers.IO) {
        val generation = com.unoone.agent.core.runtime.GlobalTaskCancellation.generation
        fun permitted() = com.unoone.agent.core.runtime.AgentRuntimeGate.isEnabled() &&
            generation == com.unoone.agent.core.runtime.GlobalTaskCancellation.generation &&
            !OfflineOnly.isOn(context) && accounts().contains(account) &&
            (context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isDeviceLocked == false
        if (!permitted() || !online()) return@withContext null
        val pass = password(account.address) ?: return@withContext null
        val read = MailReader.read(account.host, account.port, account.address, pass, 14) as? MailReader.Result.Read
        if (permitted()) read?.items?.sortedByDescending { it.uid }?.take(5) else null
    }

    /** "check my mail", "any mail from Rahul": answered from the inbox, read-only. Null when the sentence is not about mail. */
    suspend fun handle(said: String): QuickAnswers.Answer? {
        val ask = MailAsk.parse(said) ?: return null
        fun reply(text: String, ok: Boolean) = QuickAnswers.Answer(text, MailAsk.spoken(text), if (ask.detail != null) "mail_detail" else "mail", ok)
        if (ask.detail != null && com.unoone.agent.background.AgentTaskRuntime.isUnattended())
            return reply("Open UnoOne on the unlocked phone to read individual messages.", false)
        fun locked() = ask.detail != null && (context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isDeviceLocked != false
        if (locked()) return reply("Unlock the phone to read individual mail.", false)
        val all = accounts()
        if (all.isEmpty()) return reply(MailAsk.NO_ACCOUNT, false)
        if (OfflineOnly.isOn(context)) return reply(MailAsk.OFFLINE_ONLY, false)
        if (!online()) return reply(MailAsk.NO_NET, false)
        val today = LocalDate.now()
        val zone = ZoneId.systemDefault()
        // Every connected address is read, one after another, and answered under its own name: mail from
        // one inbox is never mixed into another, and an inbox that could not be read is said, not skipped.
        val shown = if (all.size == 1) MailAsk.SHOWN else MailAsk.SHOWN_EACH
        val reached = mutableListOf<String>()
        var complete = true
        val parts = all.map { account ->
            if (locked()) return@map "Unlock your phone to continue."
            if (OfflineOnly.isOn(context)) return@map "${account.address}: Offline only is now on. This inbox was skipped."
            val secret = withContext(Dispatchers.IO) { password(account.address) } ?: return@map "${account.address}: ${MailAsk.LOCKED}"
            val result = withContext(Dispatchers.IO) {
                MailReader.read(account.host, account.port, account.address, secret, ask.days, today,
                    unreadOnly = ask.unreadOnly, fromWord = ask.from?.let { MailAsk.serverWord(it) }, latest = ask.takeIf { it.detail != null })
            }
            Log.i(TAG, "mail ask: ${result.javaClass.simpleName} from=${ask.from != null} unreadOnly=${ask.unreadOnly}")
            when (result) {
                is MailReader.Result.Read -> {
                    reached.add(account.host)
                    if (ask.detail != null) {
                        val detail = result.detail
                        if (detail?.available != true) complete = false
                        val empty = if (ask.from == null) "Inbox empty." else "No matching results in the last ${ask.days} days."
                        return@map "${account.address}: ${detail?.display ?: empty}"
                    }
                    val picked = result.items.filter { (!ask.unreadOnly || it.unread) && (ask.from == null || MailAsk.matchesSender(it, ask.from)) }
                    MailAsk.say(ask, MailAsk.ranked(picked), account.address, result.capped, today, zone, shown, named = all.size > 1)
                }
                is MailReader.Result.Refused -> "${account.address}: ${MailAsk.REFUSED}" + (if (result.hint.isBlank()) "" else " " + result.hint)
                MailReader.Result.Unreachable -> "${account.address}: ${MailAsk.NO_NET}"
                MailReader.Result.Unreadable -> "${account.address}: ${MailAsk.UNREADABLE}"
                MailReader.Result.Busy -> "${account.address}: ${MailAsk.BUSY}"
                MailReader.Result.BadCertificate -> "${account.address}: ${MailAsk.BAD_CERTIFICATE}"
            }
        }
        if (locked()) return reply("Unlock the phone to read individual mail.", false)
        val note = if (reached.isEmpty()) "" else "\n🌐 Read straight from ${reached.distinct().joinToString(", ")}. Nothing was marked as read."
        return reply(parts.joinToString("\n\n") + note, complete && reached.size == all.size)
    }

    /** True when the saved password can still be unlocked on this phone (it cannot after the app's data was moved to another phone). */
    fun usable(address: String): Boolean = password(address) != null

    // ── What the Mail account screen shows. Kept here, not in the screen, so turning the phone or leaving the screen
    //    while it is signing in neither loses the result nor saves an account without saying so.
    data class Status(val busy: Boolean = false, val message: String = "")
    private val status = kotlinx.coroutines.flow.MutableStateFlow(Status())
    val state: kotlinx.coroutines.flow.StateFlow<Status> = status
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)

    fun connectFromScreen(address: String, password: String, server: MailProviders.Server) {
        if (status.value.busy) return
        status.value = Status(true, "Signing in…")
        scope.launch {
            val outcome = try { connect(address, password, server) } catch (e: Exception) { Outcome(false, "Something went wrong while signing in (${e.javaClass.simpleName}). Nothing was saved.") }
            status.value = Status(false, outcome.text)
        }
    }
    fun say(message: String) { if (!status.value.busy) status.value = Status(false, message) }

    private fun online(): Boolean = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        cm?.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: Exception) { false }

    companion object {
        const val TAG = "UnoOneMail"
        private const val PREFS = "unoone_mail_account"
        private const val KEY_ALIAS = "unoone_mail_password_key"
        private const val K_LIST = "addresses"; private const val K_HOST = "host"; private const val K_PORT = "port"; private const val K_SECRET = "secret"
        const val MAX_ACCOUNTS = 6
    }
}
