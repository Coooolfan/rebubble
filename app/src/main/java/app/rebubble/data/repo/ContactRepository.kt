package app.rebubble.data.repo

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import app.rebubble.data.local.dao.ContactDao
import app.rebubble.data.local.entity.ContactEntity
import app.rebubble.data.remote.api.BlueBubblesApi
import app.rebubble.data.remote.api.apiCall
import app.rebubble.data.remote.dto.ContactDto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

private const val LOG_TAG = "ContactRepository"

/**
 * Syncs device contacts from `GET /contact` into [ContactDao], so chat titles, notification person
 * names, and group-event sender names can resolve a handle address to a real display name instead
 * of showing the raw address.
 *
 * [syncContacts] never throws — same convention as [app.rebubble.data.sync.Reconciler.reconcile]:
 * any failure (auth, HTTP, network, decode) is caught and logged, leaving whatever contacts were
 * already persisted from a prior successful sync untouched (this never clears the table before
 * upserting).
 *
 * [ContactDto.avatar] is a base64 image blob. Each decoded avatar is content-addressed under the
 * app's private `contact-avatars` directory and [ContactEntity.avatarPath] points at that local
 * file; malformed or missing avatars fall back to the monogram/person icon with a null path.
 */
@Singleton
class ContactRepository @Inject constructor(
    private val api: BlueBubblesApi,
    private val contactDao: ContactDao,
    @param:ApplicationContext private val context: Context,
) {

    suspend fun syncContacts() {
        try {
            val contacts = apiCall { api.contacts() }
            val rows = contacts.flatMap { it.toContactEntities() }
            if (rows.isNotEmpty()) {
                contactDao.upsert(rows)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            Log.w(LOG_TAG, "syncContacts failed; keeping previously synced contacts", failure)
        }
    }

    private suspend fun ContactDto.toContactEntities(): List<ContactEntity> {
        val name = resolvedDisplayName()
        val avatarPath = persistAvatar(avatar)
        val addresses = (phoneNumbers.map { it.address } + emails.map { it.address })
            .filter { it.isNotBlank() }
        return addresses.flatMap { address ->
            val normalized = normalizeAddress(address)
            buildList {
                add(ContactEntity(address = address, displayName = name, avatarPath = avatarPath))
                if (normalized != address) {
                    add(ContactEntity(address = normalized, displayName = name, avatarPath = avatarPath))
                }
            }
        }
    }

    private suspend fun persistAvatar(avatar: String?): String? =
        withContext(Dispatchers.IO) {
            val bytes = decodeAvatar(avatar) ?: return@withContext null
            try {
                val dir = File(context.filesDir, "contact-avatars")
                if (!dir.exists()) dir.mkdirs()
                val digest = sha256(bytes)
                val file = File(dir, digest)
                if (!file.isFile) {
                    val temp = File(dir, "$digest.tmp")
                    temp.writeBytes(bytes)
                    if (!temp.renameTo(file)) {
                        temp.copyTo(file, overwrite = true)
                        temp.delete()
                    }
                }
                file.absolutePath
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                Log.w(LOG_TAG, "failed to persist contact avatar", failure)
                null
            }
        }

    private fun decodeAvatar(avatar: String?): ByteArray? {
        val raw = avatar?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val payload = raw.substringAfter(',', raw)
        val bytes = try {
            Base64.getMimeDecoder().decode(payload)
        } catch (failure: IllegalArgumentException) {
            Log.w(LOG_TAG, "contact avatar is not valid base64", failure)
            return null
        }
        if (bytes.isEmpty()) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return bytes.takeIf { options.outWidth > 0 && options.outHeight > 0 } ?: run {
            Log.w(LOG_TAG, "contact avatar is not a decodable image")
            null
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

/** displayName > "firstName lastName".trim() > nickname — first non-blank wins; else `null`. */
private fun ContactDto.resolvedDisplayName(): String? = listOfNotNull(
    displayName?.takeIf { it.isNotBlank() },
    "${firstName.orEmpty()} ${lastName.orEmpty()}".trim().takeIf { it.isNotBlank() },
    nickname?.takeIf { it.isNotBlank() },
).firstOrNull()
