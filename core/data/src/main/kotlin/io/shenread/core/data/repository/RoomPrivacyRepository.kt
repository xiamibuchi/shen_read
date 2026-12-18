package io.shenread.core.data.repository

import android.util.Base64
import androidx.annotation.VisibleForTesting
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.dao.PrivacyTargetDao
import io.shenread.core.database.entity.PrivateBookTargetEntity
import io.shenread.core.database.entity.PrivateGroupTargetEntity
import io.shenread.core.datastore.PrivacySettingsStore
import io.shenread.core.model.book.BookId
import io.shenread.core.model.privacy.PrivacySettings
import io.shenread.core.model.privacy.PrivacyUnlockValidity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomPrivacyRepository @Inject constructor(
    private val database: ShenReadDatabase,
    private val settingsStore: PrivacySettingsStore,
    @IoDispatcher private val dispatcher: CoroutineDispatcher,
) : PrivacyRepository {
    private val dao: PrivacyTargetDao get() = database.privacyTargetDao()
    private val unlockedState = MutableStateFlow(false)
    private var backgroundAt: Long? = null

    override val unlocked: StateFlow<Boolean> = unlockedState
    override val settings: Flow<PrivacySettings> = settingsStore.settings
    override val privateBooks: Flow<Set<BookId>> = dao.observePrivateBooks()
        .map { ids -> ids.map(::BookId).toSet() }
    override val privateGroups: Flow<Set<Long>> = dao.observePrivateGroups()
        .map { ids -> ids.toSet() }
    override val privateSources = settingsStore.privateSources
    override val hiddenSources = combine(privateSources, unlocked) { urls, unlocked ->
        if (unlocked) emptySet() else urls
    }

    override fun observeBookPrivate(id: BookId): Flow<Boolean> = combine(
        dao.observeBookPrivate(id.value),
        dao.observeGroupPrivateFlowForBook(id.value),
    ) { direct, group -> direct || group }

    override fun observeGroupPrivate(id: Long): Flow<Boolean> = dao.observeGroupPrivate(id)

    override suspend fun setBookPrivate(id: BookId, private: Boolean) = withContext(dispatcher) {
        if (private) check(settingsStore.settings.first().passwordConfigured) { "请先在设置中设置私密密码" }
        if (private) dao.markBook(PrivateBookTargetEntity(id.value)) else dao.unmarkBook(id.value)
    }

    override suspend fun setGroupPrivate(id: Long, private: Boolean) = withContext(dispatcher) {
        require(id > 0) { "不能设置内置分组" }
        if (private) check(settingsStore.settings.first().passwordConfigured) { "请先在设置中设置私密密码" }
        if (private) dao.markGroup(PrivateGroupTargetEntity(id)) else dao.unmarkGroup(id)
    }

    override suspend fun setSourcePrivate(url: String, private: Boolean) = withContext(dispatcher) {
        if (private) check(settingsStore.settings.first().passwordConfigured) { "请先在设置中设置私密密码" }
        if (!private) check(unlocked.value) { "请先解锁私密内容" }
        settingsStore.setSourcePrivate(url, private)
    }

    override suspend fun setPassword(password: String) = withContext(dispatcher) {
        require(
            password.length == PASSWORD_LENGTH && password.any {
                !it.isWhitespace()
            },
        ) { "密码需要正好 $PASSWORD_LENGTH 个字符" }
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val hash = derive(password, salt)
        settingsStore.setVerifier(encode(hash), encode(salt))
        unlockedState.value = false
    }

    override suspend fun verifyPassword(password: String): Boolean = withContext(dispatcher) {
        val verifier = settingsStore.verifier.first() ?: return@withContext false
        val expected = derive(password, decode(verifier.salt))
        MessageDigest.isEqual(expected, decode(verifier.hash))
    }

    override suspend fun setBiometricEnabled(enabled: Boolean) {
        settingsStore.setBiometricEnabled(enabled)
    }

    override suspend fun setValidity(value: PrivacyUnlockValidity) {
        settingsStore.setValidity(value)
        if (value == PrivacyUnlockValidity.EACH_TIME) unlockedState.value = false
    }

    override suspend fun setGracePeriod(ms: Long) = settingsStore.setGracePeriod(ms)

    override suspend fun unlock() {
        check(settingsStore.settings.first().passwordConfigured) { "请先设置私密密码" }
        unlockedState.value = true
        backgroundAt = null
    }

    override suspend fun lock() {
        unlockedState.value = false
        backgroundAt = null
    }

    override suspend fun onBackground() {
        if (settingsStore.settings.first().validity == PrivacyUnlockValidity.EACH_TIME) {
            lock()
        } else if (unlockedState.value) {
            backgroundAt = android.os.SystemClock.elapsedRealtime()
        }
    }

    override suspend fun onForeground() {
        if (!unlockedState.value) return
        val started = backgroundAt ?: return
        val grace = settingsStore.settings.first().gracePeriodMs
        if (android.os.SystemClock.elapsedRealtime() - started > grace) lock() else backgroundAt = null
    }

    @VisibleForTesting
    internal fun deriveForTest(password: String, salt: ByteArray): ByteArray = derive(password, salt)

    private fun derive(password: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, HASH_BITS))
            .encoded

    private fun encode(value: ByteArray): String = Base64.encodeToString(value, Base64.NO_WRAP)
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.DEFAULT)

    private companion object {
        const val SALT_BYTES = 16
        const val PASSWORD_LENGTH = 6
        const val HASH_BITS = 256
        const val PBKDF2_ITERATIONS = 120_000
    }
}
