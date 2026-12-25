package app.rebubble.data.repo

/** Locale-independent preview tokens stored in `chats.lastMessagePreview`. */
object ChatPreviewTokens {
    const val ATTACHMENT_PREVIEW = "📎 Attachment"
    const val GROUP_EVENT_PREVIEW = "Group event"
    const val NAMED_GROUP_EVENT_PREFIX = "Named the conversation \""
    const val NAMED_GROUP_EVENT_SUFFIX = "\""

    fun namedGroupEventPreview(title: String): String =
        "$NAMED_GROUP_EVENT_PREFIX$title$NAMED_GROUP_EVENT_SUFFIX"
}
