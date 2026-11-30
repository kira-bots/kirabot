package dev.kira.platform.keystore

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import android.util.AtomicFile
import android.util.Base64
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.UserAuthAvailability
import dev.kira.core.secrets.UserAuthResult
import dev.kira.core.secrets.UserPresenceVault
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

/**
 * Android [UserPresenceVault] (T-R1-SEC-02, AT-SEC-18).
 *
 * Values are encrypted with an AES-256-GCM Android Keystore key created with `setUserAuthenticationRequired(true)`.
 * The hardware refuses to use the key unless the user authenticated with a strong biometric or the device credential
 * in the last [AUTH_VALIDITY_SECONDS] seconds, so the app cannot decrypt a sealed value on its own. The prompt is
 * `BiometricPrompt` with the device-credential fallback (PIN, pattern or password).
 *
 * Removing the device's screen lock makes Android delete such keys; [unseal] then reports [UserAuthResult.Invalidated].
 * Ciphertexts are files under `noBackupFilesDir/kira-locked`, bound to their reference as GCM associated data.
 *
 * [activity] returns the foreground activity that hosts the prompt, or null when none is resumed.
 */
class AndroidUserPresenceVault(
    context: Context,
    private val activity: () -> FragmentActivity?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : UserPresenceVault {
    private val appContext = context.applicationContext
    private val directory = File(appContext.noBackupFilesDir, "kira-locked")
    private val mutex = Mutex()

    /** When this vault last saw the user authenticate, so one action never shows two prompts in a row. */
    @Volatile private var lastAuthenticatedAt: Long = NEVER

    override suspend fun availability(): UserAuthAvailability {
        val keyguard = appContext.getSystemService(KeyguardManager::class.java) ?: return UserAuthAvailability.UNSUPPORTED
        return if (keyguard.isDeviceSecure) UserAuthAvailability.AVAILABLE else UserAuthAvailability.NO_DEVICE_CREDENTIAL
    }

    override suspend fun authenticate(reason: String): UserAuthResult<Unit> {
        if (availability() != UserAuthAvailability.AVAILABLE) return UserAuthResult.Failed(NO_CREDENTIAL)
        val host = activity() ?: return UserAuthResult.Failed("no foreground activity to show the prompt")
        val result = prompt(host, reason)
        if (result is UserAuthResult.Success) lastAuthenticatedAt = SystemClock.elapsedRealtime()
        return result
    }

    override suspend fun seal(ref: SecretRef, value: ByteArray, reason: String): UserAuthResult<Unit> {
        if (availability() != UserAuthAvailability.AVAILABLE) return UserAuthResult.Failed(NO_CREDENTIAL)
        return withFreshAuthentication(reason) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key(createIfMissing = true))
            cipher.updateAAD(ref.value.encodeToByteArray())
            val sealed = cipher.doFinal(value)
            val iv = cipher.iv
            val payload = ByteArray(2 + iv.size + sealed.size).apply {
                this[0] = FORMAT_VERSION
                this[1] = iv.size.toByte()
                iv.copyInto(this, destinationOffset = 2)
                sealed.copyInto(this, destinationOffset = 2 + iv.size)
            }
            val file = AtomicFile(fileFor(ref))
            val out = file.startWrite()
            try {
                out.write(payload)
                file.finishWrite(out)
            } catch (t: Throwable) {
                file.failWrite(out)
                throw t
            }
            Unit
        }
    }

    override suspend fun unseal(ref: SecretRef, reason: String): UserAuthResult<ByteArray?> {
        val bytes = onIo { fileFor(ref).takeIf { it.exists() }?.let { AtomicFile(it).readFully() } }
            ?: return UserAuthResult.Success(null)
        if (bytes.size < 2 || bytes[0] != FORMAT_VERSION) return UserAuthResult.Failed("unknown sealed format")
        val ivLength = bytes[1].toInt()
        if (bytes.size < 2 + ivLength + TAG_BYTES) return UserAuthResult.Failed("truncated sealed value")
        val key = try {
            onIo { key(createIfMissing = false) }
        } catch (e: GeneralSecurityException) {
            return UserAuthResult.Failed("keystore error: ${e::class.simpleName}")
        } ?: return UserAuthResult.Invalidated
        return withFreshAuthentication(reason) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, bytes, 2, ivLength))
            cipher.updateAAD(ref.value.encodeToByteArray())
            cipher.doFinal(bytes, 2 + ivLength, bytes.size - 2 - ivLength)
        }
    }

    override suspend fun contains(ref: SecretRef): Boolean = onIo { fileFor(ref).exists() }

    override suspend fun delete(ref: SecretRef) {
        onIo {
            AtomicFile(fileFor(ref)).delete()
            // With nothing left to protect, drop the key too, so a later turn-on starts from a clean key.
            if (directory.listFiles().isNullOrEmpty()) {
                runCatching { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS) }
            }
        }
    }

    /**
     * Runs [block] with the Keystore key usable. Unless the user authenticated through this vault a moment ago, the
     * prompt is shown first; the hardware still enforces the time window, so a stale window makes [block] fail with
     * `UserNotAuthenticatedException`, which shows the prompt once more.
     */
    private suspend fun <T> withFreshAuthentication(reason: String, block: () -> T): UserAuthResult<T> {
        if (!recentlyAuthenticated()) {
            val auth = authenticate(reason)
            if (auth !is UserAuthResult.Success) return auth.retype()
        }
        repeat(2) { attempt ->
            try {
                return UserAuthResult.Success(onIo(block))
            } catch (_: UserNotAuthenticatedException) {
                if (attempt == 1) return UserAuthResult.Failed("the device did not accept the authentication")
                val auth = authenticate(reason)
                if (auth !is UserAuthResult.Success) return auth.retype()
            } catch (_: KeyPermanentlyInvalidatedException) {
                return UserAuthResult.Invalidated
            } catch (_: AEADBadTagException) {
                return UserAuthResult.Failed("sealed value failed authentication")
            } catch (e: GeneralSecurityException) {
                return UserAuthResult.Failed("keystore error: ${e::class.simpleName}")
            }
        }
        return UserAuthResult.Failed("the device did not accept the authentication")
    }

    private fun recentlyAuthenticated(): Boolean {
        val at = lastAuthenticatedAt
        return at != NEVER && SystemClock.elapsedRealtime() - at < REUSE_WINDOW_MILLIS
    }

    private suspend fun prompt(host: FragmentActivity, reason: String): UserAuthResult<Unit> =
        suspendCancellableCoroutine { continuation ->
            val executor = host.mainExecutor
            executor.execute {
                if (host.isFinishing || host.isDestroyed) {
                    if (continuation.isActive) continuation.resume(UserAuthResult.Failed("the activity is closing"))
                    return@execute
                }
                val callback = object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (continuation.isActive) continuation.resume(UserAuthResult.Success(Unit))
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        val outcome = when (errorCode) {
                            BiometricPrompt.ERROR_USER_CANCELED,
                            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                            BiometricPrompt.ERROR_CANCELED,
                            -> UserAuthResult.Cancelled
                            else -> UserAuthResult.Failed("prompt error $errorCode")
                        }
                        if (continuation.isActive) continuation.resume(outcome)
                    }
                    // onAuthenticationFailed is one rejected attempt; the prompt stays up for another try.
                }
                val prompt = BiometricPrompt(host, executor, callback)
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(reason)
                    .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
                    .setConfirmationRequired(false)
                    .build()
                continuation.invokeOnCancellation { executor.execute { prompt.cancelAuthentication() } }
                prompt.authenticate(info)
            }
        }

    private fun key(createIfMissing: Boolean): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (!createIfMissing) return null
        val builder = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(true)
            // Enrolling another fingerprint must not destroy the store key; removing the screen lock still does.
            .setInvalidatedByBiometricEnrollment(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(
                AUTH_VALIDITY_SECONDS,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(AUTH_VALIDITY_SECONDS)
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(builder.build())
            generateKey()
        }
    }

    private fun fileFor(ref: SecretRef): File {
        directory.mkdirs()
        val name = Base64.encodeToString(ref.value.encodeToByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return File(directory, name)
    }

    private suspend fun <T> onIo(block: () -> T): T = withContext(io) { mutex.withLock { block() } }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "dev.kira.locked.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FORMAT_VERSION: Byte = 1
        const val TAG_BYTES = 16
        const val AUTH_VALIDITY_SECONDS = 30
        const val REUSE_WINDOW_MILLIS = 10_000L
        const val NEVER = -1L
        const val NO_CREDENTIAL = "no screen lock is set up on this device"

        /** API 29 cannot combine a strong biometric with the device credential, so it takes the weak class. */
        val ALLOWED_AUTHENTICATORS: Int =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
            } else {
                Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL
            }

        /** A prompt result that is not a success, carried over to a step with another value type. */
        fun <T> UserAuthResult<Unit>.retype(): UserAuthResult<T> = when (this) {
            is UserAuthResult.Success -> error("a successful prompt carries no value to retype")
            UserAuthResult.Cancelled -> UserAuthResult.Cancelled
            is UserAuthResult.Failed -> this
            UserAuthResult.Invalidated -> UserAuthResult.Invalidated
        }
    }
}
