package com.nuvio.tv.core.usenet

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.profile.ProfileScopedCredentialStore
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Profile-local credentials. Keystore ciphertext is never part of profile/cloud sync. */
@Singleton
class UsenetSourceSettings @Inject constructor(
    @ApplicationContext context: Context,
    private val profiles: Lazy<ProfileManager>
) : ProfileScopedCredentialStore {
    private val preferences = context.getSharedPreferences("usenet_sources", Context.MODE_PRIVATE)
    /** Told every provider list read or saved, so a provider's statistics follow it through edits. */
    private val stats = UsenetSourceStats.get(context)
    private val revision = MutableStateFlow(0)
    private val json = Json { ignoreUnknownKeys = true }
    val snapshots get() = combine(profiles.get().activeProfileId, revision) { id, _ -> id to runCatching { read(id) } }

    // Decrypting takes a keystore round trip, and screens read the sources on the main thread:
    // each profile is decrypted once, and every later read is this copy. Guarded by this.
    private val decrypted = HashMap<Int, UsenetSourceConfiguration>()

    @Synchronized
    fun read(profileId: Int = profiles.get().activeProfileId.value): UsenetSourceConfiguration {
        decrypted[profileId]?.let { return it }
        val encrypted = preferences.getString("profile_$profileId", null) ?: return UsenetSourceConfiguration()
        // Do not silently overwrite credentials if the device keystore becomes unavailable.
        return json.decodeFromString<UsenetSourceConfiguration>(UsenetKeystore.open(encrypted, "profile_$profileId")).also {
            decrypted[profileId] = it
            stats.knowProviders(it.providers)
        }
    }

    @Synchronized
    fun update(value: UsenetSourceConfiguration, profileId: Int = profiles.get().activeProfileId.value) {
        value.validate()
        val sealed = UsenetKeystore.seal(json.encodeToString(value), "profile_$profileId")
        check(preferences.edit().putString("profile_$profileId", sealed).commit()) {
            "Could not save Usenet sources"
        }
        decrypted[profileId] = value
        stats.knowProviders(value.providers)
        revision.value += 1
    }

    @Synchronized
    override fun removeProfile(profileId: Int) {
        // Dropped first: a failed write must not leave removed credentials readable.
        decrypted.remove(profileId)
        check(preferences.edit().remove("profile_$profileId").commit())
        revision.value += 1
    }

    @Synchronized
    override fun clearAllProfiles() {
        decrypted.clear()
        check(preferences.edit().clear().commit())
        revision.value += 1
    }

}

/** AES-GCM under a key that never leaves the Android keystore; [context] is bound as associated data. */
internal object UsenetKeystore {
    private const val KEY_ALIAS = "nuvio_usenet_sources_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun seal(plain: String, context: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(context.toByteArray())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun open(sealed: String, context: String): String {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(context.toByteArray())
        return cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
    }

    @Synchronized
    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
}
