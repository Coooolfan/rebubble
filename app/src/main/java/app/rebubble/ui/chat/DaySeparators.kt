package app.rebubble.ui.chat

import app.rebubble.data.local.entity.MessageEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One row in the reverseLayout chat list (newest-first). Separators sit after the last (oldest)
 * message of each calendar day so they render above that day's bubbles.
 */
sealed interface ChatTimelineItem {
    val key: String

    data class DaySeparator(
        val label: String,
        val dayEpochDay: Long,
    ) : ChatTimelineItem {
        override val key: String get() = "day-$dayEpochDay"
    }

    data class Message(
        val entity: MessageEntity,
    ) : ChatTimelineItem {
        override val key: String get() = entity.guid
    }
}

/**
 * Inserts day separators into a newest-first [messages] list.
 *
 * Labels: localized today/yesterday/month-day relative to [nowMs] in [zone].
 */
fun insertDaySeparators(
    messages: List<MessageEntity>,
    nowMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    todayLabel: String = "Today",
    yesterdayLabel: String = "Yesterday",
    locale: Locale = Locale.getDefault(),
): List<ChatTimelineItem> {
    if (messages.isEmpty()) return emptyList()

    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val yesterday = today.minusDays(1)
    val result = ArrayList<ChatTimelineItem>(messages.size + 4)
    var currentDay: LocalDate? = null

    for (msg in messages) {
        val day = Instant.ofEpochMilli(msg.dateCreated).atZone(zone).toLocalDate()
        if (currentDay != null && day != currentDay) {
            result.add(
                ChatTimelineItem.DaySeparator(
                    label = daySeparatorLabel(currentDay, today, yesterday, todayLabel, yesterdayLabel, locale),
                    dayEpochDay = currentDay.toEpochDay(),
                ),
            )
            currentDay = day
        } else if (currentDay == null) {
            currentDay = day
        }
        result.add(ChatTimelineItem.Message(msg))
    }
    val lastDay = currentDay
    if (lastDay != null) {
        result.add(
            ChatTimelineItem.DaySeparator(
                label = daySeparatorLabel(lastDay, today, yesterday, todayLabel, yesterdayLabel, locale),
                dayEpochDay = lastDay.toEpochDay(),
            ),
        )
    }
    return result
}

internal fun daySeparatorLabel(
    day: LocalDate,
    today: LocalDate,
    yesterday: LocalDate,
    todayLabel: String = "Today",
    yesterdayLabel: String = "Yesterday",
    locale: Locale = Locale.getDefault(),
): String = when (day) {
    today -> todayLabel
    yesterday -> yesterdayLabel
    else -> {
        val pattern = if (locale.language == "zh") "M月d日" else "MMM d"
        DateTimeFormatter.ofPattern(pattern, locale).format(day)
    }
}
