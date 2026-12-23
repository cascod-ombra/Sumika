package io.github.cascodombra.sumika.tracking

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.widget.Toast
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.cascodombra.sumika.SumikaApplication
import java.io.IOException
import java.net.URI
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

private val Context.sessions by preferencesDataStore("tracking")

private object Vault {
    private val key by lazy {
        val alias = "sumika.tracking"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeySize(256).build())
            generateKey()
        }
    }

    fun seal(value: String): String = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key)
        Base64.getEncoder().encodeToString(iv + doFinal(value.toByteArray()))
    }

    fun open(value: String): String = Cipher.getInstance("AES/GCM/NoPadding").run {
        val bytes = Base64.getDecoder().decode(value)
        init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }
}

class Accounts(private val app: SumikaApplication) {
    internal val client by lazy { OkHttpClient.Builder().followRedirects(false).build() }
    val connected = MutableStateFlow<Set<Service>>(emptySet())
    private val lock = Mutex()

    init {
        app.appScope.launch(Dispatchers.IO) {
            app.sessions.data.collect { prefs ->
                connected.value = Service.entries.filter { prefs[stringPreferencesKey(it.name)] != null }.toSet()
            }
        }
    }

    private suspend fun read(name: String) = app.sessions.data.first()[stringPreferencesKey(name)]
        ?.let { JSONObject(Vault.open(it)) }

    private suspend fun save(name: String, data: JSONObject?) {
        val field = stringPreferencesKey(name)
        app.sessions.edit { if (data == null) it.remove(field) else it[field] = Vault.seal(data.toString()) }
    }

    private fun action(block: suspend () -> Unit) {
        app.appScope.launch {
            try {
                withContext(Dispatchers.IO) { lock.withLock { block() } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(app, "Tracking account error. Please try again.", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun login(service: Service) = action {
        val state = nonce()
        val verifier = nonce()
        save(service.host, JSONObject().put("state", state).put("verifier", verifier)
            .put("until", System.currentTimeMillis() + 900_000))
        val url = service.authorization(state, verifier)
        app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun logout(service: Service) = action {
        TrackPull.forget(app, service)
        save(service.host, null)
        save(service.name, null)
    }

    fun finish(callback: String) = action {
        val uri = URI(callback)
        val service = Service.entries.single { it.host == uri.host }
        val pending = checkNotNull(read(service.host))
        require(pending.getLong("until") > System.currentTimeMillis())
        val fields = service.parseCallback(uri, pending.getString("state"))
        save(service.host, null)
        val session = when (service) {
            Service.ANILIST -> JSONObject(fields)
            Service.MAL -> exchange(FormBody.Builder().add("grant_type", "authorization_code")
                .add("code", fields.getValue("code")).add("code_verifier", pending.getString("verifier")))
        }
        storeSession(service, session)
        withContext(Dispatchers.Main) {
            Toast.makeText(app, "Connected to ${service.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun exchange(form: FormBody.Builder): JSONObject {
        val request = Request.Builder().url("https://myanimelist.net/v1/oauth2/token")
            .post(form.add("client_id", MAL_ID).build()).build()
        return client.newCall(request).execute().use {
            if (it.code == 400 || it.code == 401) throw LoginRequired()
            if (!it.isSuccessful) throw IOException()
            JSONObject(it.body.string())
        }
    }

    private suspend fun storeSession(service: Service, session: JSONObject) {
        require(session.getString("access_token").isNotBlank())
        if (service == Service.MAL) require(session.getString("refresh_token").isNotBlank())
        val lifetime = session.optLong("expires_in", 31_536_000).coerceIn(1, 315_360_000)
        save(service.name, session.put("until", System.currentTimeMillis() + lifetime * 1000))
    }

    internal suspend fun identify(service: Service, token: String, owner: Long) = lock.withLock {
        val session = read(service.name) ?: throw LoginRequired()
        if (session.getString("access_token") != token || owner <= 0) throw LoginRequired()
        save(service.name, session.put("owner", owner))
    }

    internal suspend fun owner(service: Service): Long? = lock.withLock {
        read(service.name)?.optLong("owner")?.takeIf { it > 0 }
    }

    internal suspend fun token(service: Service, rejected: String? = null, owner: Long? = null): String = lock.withLock {
        val old = read(service.name) ?: throw LoginRequired()
        if (owner != null && old.optLong("owner") != owner) throw LoginRequired()
        val current = old.getString("access_token")
        if (old.getLong("until") > System.currentTimeMillis() + 60_000 && rejected != current) return current
        try {
            if (service != Service.MAL) throw LoginRequired()
            val refresh = old.getString("refresh_token")
            val fresh = exchange(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh))
            if (!fresh.has("refresh_token")) fresh.put("refresh_token", refresh)
            fresh.put("owner", old.optLong("owner"))
            storeSession(service, fresh)
            fresh.getString("access_token")
        } catch (e: LoginRequired) {
            save(service.name, null)
            throw e
        }
    }
}

internal class LoginRequired : Exception()
