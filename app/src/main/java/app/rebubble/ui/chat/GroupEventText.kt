package app.rebubble.ui.chat

import android.content.Context
import app.rebubble.R
import app.rebubble.data.local.entity.MessageEntity
import app.rebubble.data.repo.findNameByAddress
import java.util.Locale

/** Copy templates for group-event rows. Defaults keep the pure formatter testable in English. */
data class GroupEventCopy(
    val someone: String = "someone",
    val someoneCapitalized: String = "Someone",
    val you: String = "You",
    val addedFormat: String = "%1\$s added %2\$s to the conversation",
    val removedFormat: String = "%1\$s removed %2\$s from the conversation",
    val namedFormat: String = "%1\$s named the conversation \"%2\$s\"",
    val removedNameFormat: String = "%1\$s removed the name from the conversation",
    val leftFormat: String = "%1\$s left the conversation",
    val changedPhotoFormat: String = "%1\$s changed the group photo",
    val removedPhotoFormat: String = "%1\$s removed the group photo",
    val unknown: String = "Unknown group event",
)

fun localizedGroupEventCopy(context: Context): GroupEventCopy = GroupEventCopy(
    someone = context.getString(R.string.group_event_someone),
    someoneCapitalized = context.getString(R.string.group_event_someone_capitalized),
    you = context.getString(R.string.group_event_you),
    addedFormat = context.getString(R.string.group_event_added),
    removedFormat = context.getString(R.string.group_event_removed),
    namedFormat = context.getString(R.string.group_event_named),
    removedNameFormat = context.getString(R.string.group_event_removed_name),
    leftFormat = context.getString(R.string.group_event_left),
    changedPhotoFormat = context.getString(R.string.group_event_changed_photo),
    removedPhotoFormat = context.getString(R.string.group_event_removed_photo),
    unknown = context.getString(R.string.group_event_unknown),
)

/**
 * Human-readable centered label for a group-event row (`itemType != 0`).
 *
 * Mapping (BlueBubbles / upstream app):
 * - itemType 1 + action 0 → added participant
 * - itemType 1 + action 1 → removed participant
 * - itemType 2 + title → named conversation
 * - itemType 2 + no title → removed conversation name
 * - itemType 3 + 0 → left conversation
 * - itemType 3 + 1 → changed group photo
 * - itemType 3 + 2 → removed group photo
 */
fun formatGroupEventText(
    itemType: Int,
    groupActionType: Int,
    groupTitle: String?,
    senderName: String,
    otherName: String = "someone",
    copy: GroupEventCopy = GroupEventCopy(),
    locale: Locale = Locale.getDefault(),
): String {
    val name = senderName.ifBlank { copy.someoneCapitalized }
    val other = otherName.ifBlank { copy.someone }
    return when (itemType) {
        1 -> when (groupActionType) {
            0 -> String.format(locale, copy.addedFormat, name, other)
            1 -> String.format(locale, copy.removedFormat, name, other)
            else -> copy.unknown
        }
        2 -> {
            val title = groupTitle?.takeIf { it.isNotBlank() }
            if (title != null) {
                String.format(locale, copy.namedFormat, name, title)
            } else {
                String.format(locale, copy.removedNameFormat, name)
            }
        }
        3 -> when (groupActionType) {
            0 -> String.format(locale, copy.leftFormat, name)
            1 -> String.format(locale, copy.changedPhotoFormat, name)
            2 -> String.format(locale, copy.removedPhotoFormat, name)
            else -> copy.unknown
        }
        else -> copy.unknown
    }
}

fun formatGroupEventText(
    message: MessageEntity,
    senderName: String,
    otherName: String = message.text?.takeIf { it.isNotBlank() } ?: "",
    copy: GroupEventCopy = GroupEventCopy(),
    locale: Locale = Locale.getDefault(),
): String = formatGroupEventText(
    itemType = message.itemType,
    groupActionType = message.groupActionType,
    groupTitle = message.groupTitle,
    senderName = senderName,
    otherName = otherName,
    copy = copy,
    locale = locale,
)

/** Resolve a display name for the event actor. */
fun resolveGroupEventSenderName(
    isFromMe: Boolean,
    senderAddress: String?,
    contactsByAddress: Map<String, String>,
    copy: GroupEventCopy = GroupEventCopy(),
): String {
    if (isFromMe) return copy.you
    val address = senderAddress?.takeIf { it.isNotBlank() } ?: return copy.someoneCapitalized
    return contactsByAddress.findNameByAddress(address)?.takeIf { it.isNotBlank() }
        ?: copy.someoneCapitalized
}
