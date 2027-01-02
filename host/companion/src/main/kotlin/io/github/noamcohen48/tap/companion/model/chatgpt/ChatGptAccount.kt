package io.github.noamcohen48.tap.companion.model.chatgpt

import android.content.Context
import android.net.Uri
import io.github.noamcohen48.tap.companion.model.ModelProvider.Account
import io.github.noamcohen48.tap.companion.randomBytes
import io.github.noamcohen48.tap.companion.model.Vault
import io.github.noamcohen48.tap.companion.model.base64Url
import io.github.noamcohen48.tap.companion.model.smallText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

internal class ChatGptAccount(context: Context) {
    private val vault = Vault(context, "chatgpt-session", "tap-chatgpt-vault-v1")
    private val prefs = context.getSharedPreferences("chatgpt_host", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    suspend fun activeAccount(): Account? = withContext(Dispatchers.IO) {
        mutex.withLock { active(load())?.option() }
    }

    suspend fun savedAccounts(): List<Account> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val profiles = load().getJSONObject("profiles")
            profiles.keys().asSequence().map { profiles.getJSONObject(it).option() }.sortedBy { it.label }.toList()
        }
    }

    suspend fun signIn(clientId: String?, openBrowser: (Uri) -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val accounts = load()
            val profiles = accounts.getJSONObject("profiles")
            val previous = clientId?.let { profiles.getJSONObject(it) }
            val registered = previous?.getString("client")
            if (previous?.has("access") == true && previous.getLong("expires") > Instant.now().epochSecond + 60) {
                vault.write(accounts.put("active", registered))
                return@withLock
            }
            val hostId = prefs.getString("host_id", null) ?: "urn:uuid:${UUID.randomUUID()}".also {
                check(prefs.edit().putString("host_id", it).commit()) { "Could not save Tap’s sign-in identifier." }
            }
            val state = randomBytes().base64Url()
            val nonce = randomBytes().base64Url()
            val verifier = randomBytes().base64Url()
            LocalOAuthCallback().use { callback ->
                val authorize = Uri.parse("$OPENAI_ISSUER/api/accounts/authorize").buildUpon()
                    .appendQueryParameter("client_id", registered ?: "dynamic_agent_client")
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("redirect_uri", callback.redirectUri)
                    .appendQueryParameter("scope", "openid profile email offline_access resource.invoke $PLAN_SCOPE")
                    .appendQueryParameter("resource", OPENAI_RESOURCE)
                    .appendQueryParameter("state", state)
                    .appendQueryParameter("nonce", nonce)
                    .appendQueryParameter("ext_agent_host_id", hostId)
                    .appendQueryParameter("code_challenge_method", "S256")
                    .appendQueryParameter("code_challenge", MessageDigest.getInstance("SHA-256")
                        .digest(verifier.encodeToByteArray()).base64Url())
                if (registered == null) authorize.appendQueryParameter("agent_name_hint", "Ask Tap")
                else previous.optString("id_token").takeIf { it.isNotBlank() }?.let {
                    authorize.appendQueryParameter("id_token_hint", it)
                }
                withContext(Dispatchers.Main.immediate) { openBrowser(authorize.build()) }
                val result = withTimeout(180_000) { callback.await(state) }
                check(result["error"] == null) { "ChatGPT sign-in was declined." }
                val client = result["client_id"] ?: registered
                check(client != null && client.isNotBlank() && client.length <= 256 && client != "dynamic_agent_client" &&
                    (registered == null || registered == client)
                ) { "ChatGPT did not finish registering Ask Tap." }
                val tokens = postForm("/token", mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to client,
                    "code" to (result["code"] ?: error("ChatGPT returned no authorization code.")),
                    "redirect_uri" to callback.redirectUri,
                    "code_verifier" to verifier,
                    "resource" to OPENAI_RESOURCE,
                ))
                val identity = verifyIdToken(tokens.getString("id_token"), client, nonce)
                check(previous == null || previous.getString("subject") == identity.subject) {
                    "ChatGPT returned a different account. Select Add account to authorize it separately."
                }
                check(!profiles.has(client) || profiles.getJSONObject(client).getString("subject") == identity.subject) {
                    "This client belongs to a different saved ChatGPT account."
                }
                profiles.put(client, session(tokens, client, identity, previous))
                vault.write(accounts.put("active", client))
            }
        }
    }

    suspend fun accessToken(): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val accounts = load()
            val saved = active(accounts) ?: error("Connect your ChatGPT account first.")
            if (saved.getLong("expires") > Instant.now().epochSecond + 210) return@withLock saved.getString("access")
            val client = saved.getString("client")
            val subject = saved.getString("subject")
            // Complete a rotating refresh and persist the replacement as one operation.
            withContext(NonCancellable) {
                val tokens = postForm("/token", mapOf(
                    "grant_type" to "refresh_token",
                    "client_id" to client,
                    "refresh_token" to saved.getString("refresh"),
                    "resource" to OPENAI_RESOURCE,
                ))
                if (tokens.has("id_token")) {
                    check(verifyIdToken(tokens.getString("id_token"), client, null).subject == subject) {
                        "ChatGPT returned a different account. Sign in again."
                    }
                }
                val updated = session(tokens, client, VerifiedIdentity(subject, saved.optString("email").ifBlank { null }), saved)
                accounts.getJSONObject("profiles").put(client, updated)
                vault.write(accounts)
                updated.getString("access")
            }
        }
    }

    suspend fun signOut(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val accounts = load()
            val saved = active(accounts)
            try {
                if (saved == null) false else {
                    postForm("/revoke", mapOf(
                        "token" to saved.getString("refresh"),
                        "token_type_hint" to "refresh_token",
                        "client_id" to saved.getString("client"),
                    ))
                    true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                listOf("access", "refresh", "expires", "scope", "id_token").forEach { saved?.remove(it) }
                accounts.remove("active")
                vault.write(accounts)
            }
        }
    }

    private fun load(): JSONObject = vault.read() ?: JSONObject().put("profiles", JSONObject())

    private fun active(accounts: JSONObject): JSONObject? =
        accounts.getJSONObject("profiles").optJSONObject(accounts.optString("active"))?.takeIf { it.has("access") }

    private fun JSONObject.option(): Account {
        val id = getString("client")
        val email = optString("email").ifBlank { "ChatGPT" }
        return Account(id, "$email · ${id.takeLast(7)}", email)
    }

    private fun session(tokens: JSONObject, client: String, identity: VerifiedIdentity, previous: JSONObject?): JSONObject {
        val scope = tokens.optString("scope", previous?.optString("scope").orEmpty())
        check(PLAN_SCOPE in scope.split(' ')) { "This ChatGPT account did not grant plan usage to Tap." }
        check(tokens.optString("token_type").equals("Bearer", ignoreCase = true)) { "Unexpected ChatGPT credential type." }
        val expiry = tokens.getLong("expires_in")
        check(expiry in 1..86_400 * 7) { "Unexpected ChatGPT credential lifetime." }
        return JSONObject()
            .put("client", client).put("subject", identity.subject).put("email", identity.email.orEmpty())
            .put("scope", scope)
            .put("id_token", tokens.optString("id_token", previous?.optString("id_token").orEmpty()))
            .put("access", tokens.getString("access_token")).put("refresh", tokens.getString("refresh_token"))
            .put("expires", Instant.now().epochSecond + expiry)
    }

    private suspend fun postForm(path: String, fields: Map<String, String>): JSONObject {
        val form = FormBody.Builder().apply { fields.forEach { (key, value) -> add(key, value) } }.build()
        val request = Request.Builder().url("$OPENAI_ISSUER/api/accounts/oauth$path").post(form).build()
        return chatGptHttp.request(request) { response ->
            check(response.isSuccessful) {
                if (path == "/revoke") "ChatGPT sign-out could not be confirmed."
                else "ChatGPT authorization failed (HTTP ${response.code}). Try signing in again."
            }
            if (path == "/revoke") JSONObject() else JSONObject(requireNotNull(response.body).smallText())
        }
    }

    private companion object {
        const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    }
}
