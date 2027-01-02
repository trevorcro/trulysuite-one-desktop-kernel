package org.unifiedhub.truly_contacts_write

import android.app.Activity
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.provider.ContactsContract
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import org.unifiedhub.truly_device.ContactsChannel

/**
 * The changes made to the phone's contacts, on the
 * `trustedmutuals/contacts_write` channel
 * (lib/src/contact_account_writes.dart): moved out of truly_device's
 * ContactsChannel.kt (the user asked, 2026-11-01: "anything that needs
 * write permission should be done in a different package"), so only an app
 * depending on this package holds WRITE_CONTACTS. Listing the places and
 * the phone's own editor stay truly_device's.
 *
 *   copyAccount       -> every contact of one place copied into another
 *   copyProgress      -> how far that copy has got
 *   deleteAccount     -> every contact of one place deleted
 *   deleteFromAccount -> some contacts' copies in one place deleted
 *   setTrueContactId  -> a Truly Suite ID filed on a contact
 *   writeFrequency    -> each contact's UnifiedHubFrequency written into it
 *                        (moved from truly_hub's FrequencyChannel.kt)
 */
class ContactsWriteChannel(private val activity: Activity) {
    companion object {
        const val CHANNEL = "trustedmutuals/contacts_write"

        /** The custom IM protocol a contact's Truly Suite ID is filed under. */
        const val TRUE_CONTACT_ID = "TrueContactId"

        /** The contacts copy under way: people looked at so far, of all (copyAccountContacts). */
        @Volatile var copyDone = 0
        @Volatile var copyTotal = 0
    }

    fun register(messenger: BinaryMessenger) {
        MethodChannel(messenger, CHANNEL).setMethodCallHandler { call, result ->
            when (call.method) {
                "copyAccount" -> copyAccountContacts(call, result)
                // How far the copy under way has got (people looked at, of all).
                "copyProgress" -> result.success(mapOf("done" to copyDone, "total" to copyTotal))
                "deleteAccount" -> deleteAccountContacts(call, result)
                "deleteFromAccount" -> deleteFromAccount(call, result)
                "setTrueContactId" -> setTrueContactId(call, result)
                "writeFrequency" -> {
                    @Suppress("UNCHECKED_CAST")
                    val wanted = (call.arguments as? Map<String, Any?>)
                        ?.mapNotNull { (k, v) -> (v as? Number)?.let { k to it.toLong() } }
                        ?.toMap()
                        .orEmpty()
                    Thread {
                        val written = try {
                            writeFrequency(wanted)
                        } catch (e: Exception) {
                            // No permission, a provider that refused: kept in memory only.
                            null
                        }
                        activity.runOnUiThread { result.success(written) }
                    }.start()
                }
                else -> result.notImplemented()
            }
        }
    }

    private val resolver: ContentResolver get() = activity.contentResolver

    /**
     * Accounts whose contacts only their own app may change (WhatsApp,
     * Signal, ...): a row written there could be wiped on its next sync.
     */
    private fun readOnlyAccountTypes(): Set<String> =
        ContentResolver.getSyncAdapterTypes()
            .filter { it.authority == ContactsContract.AUTHORITY && !it.supportsUploading() }
            .map { it.accountType }
            .toSet()

    // ------------------------------------------- copying and deleting places

    /**
     * The selection for one place's raw contacts: an account by type and
     * name, or — both empty — the phone's own storage, which files its
     * contacts under no account at all.
     */
    private fun accountSelection(type: String, name: String): Pair<String, Array<String>> =
        if (type.isEmpty() && name.isEmpty()) {
            Pair(
                "${ContactsContract.RawContacts.ACCOUNT_TYPE} IS NULL AND " +
                    "${ContactsContract.RawContacts.DELETED} = 0",
                emptyArray(),
            )
        } else {
            Pair(
                "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND " +
                    "${ContactsContract.RawContacts.ACCOUNT_NAME} = ? AND " +
                    "${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(type, name),
            )
        }

    /** What a copy carries across: a person's own details, not an app's. */
    private val copiedKinds = setOf(
        ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Im.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Relation.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.SipAddress.CONTENT_ITEM_TYPE,
        ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE,
    )

    /**
     * Copies every contact in one place into another, as new contacts
     * there. Each contact's own details go across (name, numbers, emails,
     * addresses, and so on); groups and what messaging apps add of their
     * own do not, since they belong to the place they came from. Android
     * joins the copy to the original, so it still shows as one person.
     *
     * Answers how many were copied. Runs off the main thread.
     */
    private fun copyAccountContacts(call: MethodCall, result: MethodChannel.Result) {
        val fromType = call.argument<String>("fromType") ?: ""
        val fromName = call.argument<String>("fromName") ?: ""
        val toType = call.argument<String>("toType") ?: ""
        val toName = call.argument<String>("toName") ?: ""
        val skipExisting = call.argument<Boolean>("skipExisting") ?: false
        // Leaves out a contact any of whose phone numbers the target already
        // has (the user asked, 2026-10-17: the device's own contacts last,
        // only those whose number is not in Truly Suite Cloud).
        val skipKnownNumbers = call.argument<Boolean>("skipKnownNumbers") ?: false
        Thread {
            try {
                val (selection, args) = accountSelection(fromType, fromName)
                val rawIds = mutableListOf<Pair<Long, Long>>()
                resolver.query(
                    ContactsContract.RawContacts.CONTENT_URI,
                    arrayOf(ContactsContract.RawContacts._ID, ContactsContract.RawContacts.CONTACT_ID),
                    selection,
                    args,
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) rawIds.add(Pair(cursor.getLong(0), cursor.getLong(1)))
                }
                // Same person = same aggregate contact: one already kept in the target is skipped.
                val inTarget = HashSet<Long>()
                if (skipExisting) {
                    val (toSelection, toArgs) = accountSelection(toType, toName)
                    resolver.query(
                        ContactsContract.RawContacts.CONTENT_URI,
                        arrayOf(ContactsContract.RawContacts.CONTACT_ID),
                        toSelection,
                        toArgs,
                        null,
                    )?.use { cursor -> while (cursor.moveToNext()) inTarget.add(cursor.getLong(0)) }
                }

                // The target's numbers, compared by their last ten digits.
                val knownNumbers = HashSet<String>()
                if (skipKnownNumbers) {
                    val (toSelection, toArgs) = accountSelection(toType, toName)
                    resolver.query(
                        ContactsContract.Data.CONTENT_URI,
                        arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                        "${ContactsContract.Data.MIMETYPE} = ? AND ($toSelection)",
                        arrayOf(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, *toArgs),
                        null,
                    )?.use { cursor ->
                        while (cursor.moveToNext()) numberKey(cursor.getString(0))?.let { knownNumbers.add(it) }
                    }
                }

                val columns = arrayOf(ContactsContract.Data.MIMETYPE) +
                    (1..15).map { "data$it" }.toTypedArray()
                var copied = 0
                copyDone = 0
                copyTotal = rawIds.size
                // Written many people at a time, not one write each: a whole
                // address book goes up in one copy.
                val batch = ArrayList<ContentProviderOperation>()
                var inBatch = 0
                fun flush() {
                    if (batch.isEmpty()) return
                    resolver.applyBatch(ContactsContract.AUTHORITY, batch)
                    copied += inBatch
                    batch.clear()
                    inBatch = 0
                }
                for ((rawId, contactId) in rawIds) {
                    copyDone++
                    if (skipExisting && contactId > 0 && !inTarget.add(contactId)) continue
                    val ops = ArrayList<ContentProviderOperation>()
                    val numbers = ArrayList<String>()
                    val rawIndex = batch.size
                    ops.add(
                        ContentProviderOperation
                            .newInsert(ContactsContract.RawContacts.CONTENT_URI)
                            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, toType.ifEmpty { null })
                            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, toName.ifEmpty { null })
                            .build(),
                    )
                    resolver.query(
                        ContactsContract.Data.CONTENT_URI,
                        columns,
                        "${ContactsContract.Data.RAW_CONTACT_ID} = ?",
                        arrayOf(rawId.toString()),
                        null,
                    )?.use { cursor ->
                        while (cursor.moveToNext()) {
                            val mime = cursor.getString(0) ?: continue
                            if (mime !in copiedKinds) continue
                            if (mime == ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE) {
                                numberKey(cursor.getString(1))?.let { numbers.add(it) }
                            }
                            val insert = ContentProviderOperation
                                .newInsert(ContactsContract.Data.CONTENT_URI)
                                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawIndex)
                                .withValue(ContactsContract.Data.MIMETYPE, mime)
                            for (i in 1..15) {
                                val column = "data$i"
                                when (cursor.getType(i)) {
                                    android.database.Cursor.FIELD_TYPE_NULL -> {}
                                    android.database.Cursor.FIELD_TYPE_BLOB ->
                                        insert.withValue(column, cursor.getBlob(i))
                                    else -> insert.withValue(column, cursor.getString(i))
                                }
                            }
                            ops.add(insert.build())
                        }
                    }
                    // Nothing of the person's own to carry: nothing to make.
                    if (ops.size == 1) continue
                    if (skipKnownNumbers && numbers.any { it in knownNumbers }) continue
                    knownNumbers.addAll(numbers)
                    batch.addAll(ops)
                    inBatch++
                    if (batch.size >= 400) flush()
                }
                flush()
                copyDone = copyTotal
                activity.runOnUiThread { result.success(copied) }
            } catch (e: Exception) {
                activity.runOnUiThread { result.error("copy", e.message ?: e.toString(), null) }
            }
        }.start()
    }

    /** A phone number's last ten digits, the way two copies of it are matched; null with too few. */
    private fun numberKey(number: String?): String? {
        val digits = number?.filter { it.isDigit() } ?: return null
        if (digits.length < 7) return null
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    /**
     * Deletes every contact in one place — that place's copy only: the same
     * person kept elsewhere stays there. For an account that syncs (Google,
     * Exchange, …) the deletion goes to the account too, as it would from
     * the phone's own Contacts app.
     *
     * Answers how many were deleted. Runs off the main thread.
     */
    private fun deleteAccountContacts(call: MethodCall, result: MethodChannel.Result) {
        val type = call.argument<String>("type") ?: ""
        val name = call.argument<String>("name") ?: ""
        Thread {
            try {
                val (selection, args) = accountSelection(type, name)
                val deleted = resolver.delete(
                    ContactsContract.RawContacts.CONTENT_URI,
                    selection,
                    args,
                )
                activity.runOnUiThread { result.success(deleted) }
            } catch (e: Exception) {
                activity.runOnUiThread { result.error("delete", e.message ?: e.toString(), null) }
            }
        }.start()
    }

    /**
     * The copies in one place (type, name) of the contacts with these ids
     * (the aggregate ids the plugin gives), deleted: the same person kept
     * in another place stays (the user asked, 2026-10-27: duplicates
     * cleaned up in one store). Answers how many copies went.
     */
    private fun deleteFromAccount(call: MethodCall, result: MethodChannel.Result) {
        val type = call.argument<String>("type") ?: ""
        val name = call.argument<String>("name") ?: ""
        val ids = call.argument<List<String>>("contactIds").orEmpty().filter { id -> id.all { it.isDigit() } && id.isNotEmpty() }
        Thread {
            try {
                val (selection, args) = accountSelection(type, name)
                var deleted = 0
                for (chunk in ids.chunked(200)) {
                    deleted += resolver.delete(
                        ContactsContract.RawContacts.CONTENT_URI,
                        "$selection AND ${ContactsContract.RawContacts.CONTACT_ID} IN (${chunk.joinToString(",")})",
                        args,
                    )
                }
                activity.runOnUiThread { result.success(deleted) }
            } catch (e: Exception) {
                activity.runOnUiThread { result.error("delete", e.message ?: e.toString(), null) }
            }
        }.start()
    }

    // ------------------------------------------------------- TrueContactId

    /**
     * Files a Truly Suite ID on a contact as an IM row under the custom
     * protocol "TrueContactId", which the phone's contacts app shows as a
     * labelled field. Any such row already on the contact is replaced, so
     * there is only ever one.
     *
     * Written here rather than through the contacts plugin: its update
     * deletes every field of every linked part of the contact and writes
     * them back into one part, which would undo the phone's own linking.
     * Only the TrueContactId rows are touched here.
     *
     * contactId is the aggregate contact's id, as the plugin gives it. The
     * row goes into a part whose account can be written to, preferring one
     * that already holds a TrueContactId, then the oldest. Answers true or
     * false and never an error. Runs off the main thread.
     */
    @Suppress("DEPRECATION")
    private fun setTrueContactId(call: MethodCall, result: MethodChannel.Result) {
        val contactId = call.argument<String>("contactId") ?: ""
        val userId = call.argument<String>("userId") ?: ""
        if (contactId.isEmpty() || userId.isEmpty()) {
            result.success(false)
            return
        }
        Thread {
            val ok = try {
                val imType = ContactsContract.CommonDataKinds.Im.CONTENT_ITEM_TYPE
                val protocolColumn = ContactsContract.CommonDataKinds.Im.PROTOCOL
                val customColumn = ContactsContract.CommonDataKinds.Im.CUSTOM_PROTOCOL
                val custom = ContactsContract.CommonDataKinds.Im.PROTOCOL_CUSTOM.toString()

                val readOnly = readOnlyAccountTypes()

                val parts = mutableListOf<Pair<Long, String?>>()
                resolver.query(
                    ContactsContract.RawContacts.CONTENT_URI,
                    arrayOf(ContactsContract.RawContacts._ID, ContactsContract.RawContacts.ACCOUNT_TYPE),
                    "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                    arrayOf(contactId),
                    "${ContactsContract.RawContacts._ID} ASC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) parts.add(Pair(cursor.getLong(0), cursor.getString(1)))
                }
                if (parts.isEmpty()) {
                    false
                } else {
                    val rawIds = parts.map { it.first }
                    // Every TrueContactId row across the contact's parts.
                    val rows = "${ContactsContract.Data.RAW_CONTACT_ID} IN (${rawIds.joinToString(",") { "?" }}) AND " +
                        "${ContactsContract.Data.MIMETYPE} = ? AND $protocolColumn = ? AND $customColumn = ?"
                    val rowArgs = (rawIds.map { it.toString() } + listOf(imType, custom, TRUE_CONTACT_ID)).toTypedArray()
                    val holding = mutableSetOf<Long>()
                    resolver.query(
                        ContactsContract.Data.CONTENT_URI,
                        arrayOf(ContactsContract.Data.RAW_CONTACT_ID),
                        rows,
                        rowArgs,
                        null,
                    )?.use { cursor -> while (cursor.moveToNext()) holding.add(cursor.getLong(0)) }

                    val writable = parts.filter { it.second == null || it.second !in readOnly }
                    val target = (writable.firstOrNull { it.first in holding }
                        ?: writable.firstOrNull()
                        ?: parts.first()).first

                    val ops = ArrayList<ContentProviderOperation>()
                    ops.add(
                        ContentProviderOperation
                            .newDelete(ContactsContract.Data.CONTENT_URI)
                            .withSelection(rows, rowArgs)
                            .build(),
                    )
                    // Id 0: the mark taken off, nothing put back (a Truly ID
                    // given to someone else after a rebuild; 2026-10-15).
                    if (userId != "0") ops.add(
                        ContentProviderOperation
                            .newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValue(ContactsContract.Data.RAW_CONTACT_ID, target)
                            .withValue(ContactsContract.Data.MIMETYPE, imType)
                            .withValue(ContactsContract.CommonDataKinds.Im.DATA, userId)
                            .withValue(ContactsContract.CommonDataKinds.Im.TYPE, ContactsContract.CommonDataKinds.Im.TYPE_OTHER)
                            .withValue(protocolColumn, ContactsContract.CommonDataKinds.Im.PROTOCOL_CUSTOM)
                            .withValue(customColumn, TRUE_CONTACT_ID)
                            .build(),
                    )
                    resolver.applyBatch(ContactsContract.AUTHORITY, ops)
                    true
                }
            } catch (e: Exception) {
                // No permission, a provider that refused, a contact that went:
                // the link is a nicety, so the answer is just "not done".
                false
            }
            activity.runOnUiThread { result.success(ok) }
        }.start()
    }

    // ------------------------------------------------ UnifiedHubFrequency

    /** contactId -> the UnifiedHubFrequency it carries now. */
    private fun readFrequency(): Map<String, Long> {
        val found = HashMap<String, Long>()
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.DATA1),
            "${ContactsContract.Data.MIMETYPE} = ?",
            arrayOf(ContactsChannel.FREQUENCY_MIME),
            null,
        )?.use {
            while (it.moveToNext()) {
                val value = it.getString(1)?.toLongOrNull() ?: continue
                found[it.getLong(0).toString()] = value
            }
        }
        return found
    }

    /**
     * Writes each changed count into its contact, as a data row of its own
     * MIME type (ContactsChannel.FREQUENCY_MIME, value in DATA1) on the
     * contact's first part in an account this app may write to, like the
     * TrueContactId row; answers how many were written. Contacts in
     * accounts only their own app may change (WhatsApp, Signal...) are
     * written on another part of the contact when it has one. Moved from
     * truly_hub's FrequencyChannel.kt (2026-11-01), which reads them.
     */
    private fun writeFrequency(wanted: Map<String, Long>): Int {
        if (wanted.isEmpty()) return 0
        val now = readFrequency()
        val changed = wanted.filter { (id, count) -> now[id] != count }
        if (changed.isEmpty()) return 0
        val readOnly = readOnlyAccountTypes()

        val ops = ArrayList<ContentProviderOperation>()
        var written = 0
        for ((contactId, count) in changed) {
            // Its parts, and the row this app wrote before, if any.
            val parts = mutableListOf<Pair<Long, String?>>()
            resolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts._ID, ContactsContract.RawContacts.ACCOUNT_TYPE),
                "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(contactId),
                "${ContactsContract.RawContacts._ID} ASC",
            )?.use { while (it.moveToNext()) parts.add(Pair(it.getLong(0), it.getString(1))) }
            val part = parts.firstOrNull { it.second !in readOnly } ?: continue
            var rowId: Long? = null
            resolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data._ID),
                "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                arrayOf(contactId, ContactsChannel.FREQUENCY_MIME),
                null,
            )?.use { if (it.moveToFirst()) rowId = it.getLong(0) }
            val row = rowId
            ops.add(
                if (row != null) {
                    ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                        .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(row.toString()))
                        .withValue(ContactsContract.Data.DATA1, count.toString())
                        .build()
                } else {
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, part.first)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsChannel.FREQUENCY_MIME)
                        .withValue(ContactsContract.Data.DATA1, count.toString())
                        .build()
                },
            )
            written++
            // In batches, so one bad contact does not lose the rest.
            if (ops.size >= 200) {
                resolver.applyBatch(ContactsContract.AUTHORITY, ArrayList(ops))
                ops.clear()
            }
        }
        if (ops.isNotEmpty()) resolver.applyBatch(ContactsContract.AUTHORITY, ops)
        return written
    }
}
