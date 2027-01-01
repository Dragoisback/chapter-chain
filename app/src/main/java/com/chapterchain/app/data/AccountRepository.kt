package com.chapterchain.app.data

import com.chapterchain.app.data.db.AccountEntity
import com.chapterchain.app.data.db.AppDatabase
import com.chapterchain.app.domain.Account
import com.chapterchain.app.domain.Credentials
import com.chapterchain.app.security.CredentialCipher
import com.chapterchain.app.security.SealedCredentials
import com.chapterchain.app.webview.ProfileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** A problem with what was typed, worded for the person typing it. */
class FormException(message: String) : Exception(message)

/** On edit, an empty password means "keep the saved one". */
class AccountForm(
    val displayName: String,
    val email: String,
    val password: String,
    val isEnabled: Boolean,
    val reloginDays: Int?,
)

class AccountRepository(
    private val db: AppDatabase,
    private val cipher: CredentialCipher,
    private val profiles: ProfileManager,
) {
    private val dao get() = db.accountDao()

    fun observe(): Flow<List<Account>> = dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    suspend fun byId(id: Long): Account? = dao.byId(id)?.toDomain()

    /** For pre-filling the edit form. Empty when there is none or it cannot be read. */
    suspend fun savedEmail(id: Long): String = withContext(Dispatchers.IO) {
        dao.byId(id)?.let { openOrNull(it) }?.email.orEmpty()
    }

    /** Creates the account when [id] is null. Returns the account id. */
    suspend fun save(id: Long?, form: AccountForm): Long = withContext(Dispatchers.IO) {
        val name = form.displayName.trim()
        val email = form.email.trim()
        if (name.isEmpty()) throw FormException("Enter a display name.")
        if (dao.all().any { it.id != id && it.displayName.equals(name, ignoreCase = true) }) {
            throw FormException("Another account already uses that name.")
        }
        val days = form.reloginDays
        if (days != null && days !in 1..90) throw FormException("Re-login interval must be 1 to 90 days.")

        if (id == null) {
            if (email.isEmpty() || form.password.isEmpty()) throw FormException("Enter the email and password.")
            val profileName = profiles.newProfileName()
            val sealed = cipher.seal(profileName, Credentials(email, form.password))
            dao.insert(
                AccountEntity(
                    displayName = name,
                    profileName = profileName,
                    encryptedEmail = sealed.email,
                    encryptedPassword = sealed.password,
                    encryptionIv = sealed.iv,
                    forceReloginIntervalDays = days,
                    isEnabled = form.isEnabled,
                    sortOrder = dao.nextSortOrder(),
                ),
            )
        } else {
            val row = dao.byId(id) ?: throw FormException("This account no longer exists.")
            var updated = row.copy(displayName = name, isEnabled = form.isEnabled, forceReloginIntervalDays = days)
            val old = openOrNull(row)
            val password = form.password.ifEmpty { old?.password.orEmpty() }
            if (email.isNotEmpty() || password.isNotEmpty()) {
                if (email.isEmpty() || password.isEmpty()) {
                    throw FormException("Enter both the email and the password.")
                }
                if (old == null || old.email != email || old.password != password) {
                    val sealed = cipher.seal(row.profileName, Credentials(email, password))
                    // New credentials: the next run must sign in afresh with them.
                    updated = updated.copy(
                        encryptedEmail = sealed.email,
                        encryptedPassword = sealed.password,
                        encryptionIv = sealed.iv,
                        lastForceLoginAt = null,
                    )
                }
            }
            dao.update(updated)
            id
        }
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = dao.setEnabled(id, enabled)

    /** Records a sign-in you completed yourself in the account browser. */
    suspend fun markSignedIn(id: Long, at: Long) = dao.setLastForceLogin(id, at)

    /** Deletes the account, its novels, its encrypted credentials and its browser profile. */
    suspend fun delete(id: Long) {
        val row = dao.byId(id) ?: return
        dao.delete(id)
        profiles.delete(row.profileName)
    }

    private fun openOrNull(row: AccountEntity): Credentials? {
        if (!row.hasCredentials) return null
        return runCatching {
            cipher.open(row.profileName, SealedCredentials(row.encryptedEmail!!, row.encryptedPassword!!, row.encryptionIv!!))
        }.getOrNull()
    }
}
