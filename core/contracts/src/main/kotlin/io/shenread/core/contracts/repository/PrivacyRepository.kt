package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookId
import io.shenread.core.model.privacy.PrivacySettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface PrivacyRepository {
    val settings: Flow<PrivacySettings>
    val unlocked: StateFlow<Boolean>
    val privateBooks: Flow<Set<BookId>>
    val privateGroups: Flow<Set<Long>>
    val privateSources: Flow<Set<String>>
    val hiddenSources: Flow<Set<String>>

    fun observeBookPrivate(id: BookId): Flow<Boolean>
    fun observeGroupPrivate(id: Long): Flow<Boolean>
    suspend fun setBookPrivate(id: BookId, private: Boolean)
    suspend fun setGroupPrivate(id: Long, private: Boolean)
    suspend fun setSourcePrivate(url: String, private: Boolean)
    suspend fun setPassword(password: String)
    suspend fun verifyPassword(password: String): Boolean
    suspend fun setBiometricEnabled(enabled: Boolean)
    suspend fun setValidity(value: io.shenread.core.model.privacy.PrivacyUnlockValidity)
    suspend fun setGracePeriod(ms: Long)
    suspend fun unlock()
    suspend fun lock()
    suspend fun onBackground()
    suspend fun onForeground()
}
