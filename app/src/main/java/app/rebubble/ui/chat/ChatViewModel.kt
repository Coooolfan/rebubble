package app.rebubble.ui.chat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rebubble.R
import app.rebubble.data.local.dao.AttachmentDao
import app.rebubble.data.local.dao.ContactDao
import app.rebubble.data.local.entity.AttachmentEntity
import app.rebubble.data.local.entity.MessageEntity
import app.rebubble.data.outbox.OutboxRepository
import app.rebubble.data.repo.AttachmentRepository
import app.rebubble.data.repo.ChatRepository
import app.rebubble.data.repo.MessageRepository
import app.rebubble.notifications.ActiveChatTracker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import javax.inject.Inject

@HiltViewModel
class ChatViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val messageRepository: MessageRepository,
    private val outboxRepository: OutboxRepository,
    private val attachmentRepository: AttachmentRepository,
    private val chatRepository: ChatRepository,
    private val attachmentDao: AttachmentDao,
    private val contactDao: ContactDao,
    private val activeChatTracker: ActiveChatTracker,
    @param:ApplicationContext private val appContext: Context,
) : ViewModel() {

    val chatGuid: String = checkNotNull(savedStateHandle.get<String>("guid")) {
        "Missing nav arg guid"
    }

    private val endReached = MutableStateFlow(false)
    private val loadOlderMutex = Mutex()
    private val transientError = MutableStateFlow<String?>(null)
    private val pendingScrollToBottom = MutableStateFlow(false)
    private var initialBackfillAttempted = false

    private val chatMeta = chatRepository.observeChats()
        .map { chats -> chats.find { it.guid == chatGuid } }
        .distinctUntilChanged()

    private val messagesFlow = messageRepository.observeMessages(chatGuid)

    private val attachmentsFlow = attachmentDao.observeForChat(chatGuid)

    private val contactsFlow = contactDao.observeContacts()
        .map { list -> list.associate { it.address to (it.displayName ?: "") } }
        .distinctUntilChanged()

    val uiState: StateFlow<ChatUiState> = combine(
        messagesFlow,
        attachmentsFlow,
        chatMeta,
        contactsFlow,
        endReached,
    ) { messages, attachments, chat, contacts, reached ->
        val byMessage = attachments.groupBy { it.messageGuid }
        ChatUiState(
            title = chat?.title ?: chatGuid,
            isSms = chatGuid.startsWith(SMS_GUID_PREFIX),
            avatarPath = chat?.avatarPath,
            isGroup = chat?.isGroup == true,
            items = buildChatItems(
                messagesNewestFirst = messages,
                attachmentsByMessage = byMessage,
                contactsByAddress = contacts,
                todayLabel = appContext.getString(R.string.today),
                yesterdayLabel = appContext.getString(R.string.yesterday),
                groupEventCopy = localizedGroupEventCopy(appContext),
            ),
            endReached = reached,
            loading = false,
        )
    }.combine(transientError) { state, error ->
        state.copy(transientError = error)
    }.combine(pendingScrollToBottom) { state, scroll ->
        state.copy(pendingScrollToBottom = scroll)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatUiState(
            title = chatGuid,
            isSms = chatGuid.startsWith(SMS_GUID_PREFIX),
            loading = true,
        ),
    )

    /**
     * Screen enter (RESUMED) — activates T15 notification suppression for this chat and clears its
     * unread badge. Marking the tracker first is deliberate: any message ingested between here and
     * the `clearUnread` write is already suppressed by the tracker, so the count cannot be left
     * stranded at a value the user never saw.
     */
    fun onEnter() {
        activeChatTracker.current.value = chatGuid
        viewModelScope.launch {
            chatRepository.clearUnread(chatGuid)
        }
        backfillInitialHistoryIfNeeded()
    }

    /**
     * First-enter backfill after Room's first real emission. Incremental sync starts at the
     * onboarding watermark, so older history can be absent even when the chat list has a preview.
     * Fetch the latest page when local storage is empty; when only a small post-onboarding window
     * exists, continue backwards from its oldest message. Fewer than [PAGE_SIZE] rows is the only
     * cheap local signal that history may be incomplete; duplicates are merged by the ingestor.
     */
    private fun backfillInitialHistoryIfNeeded() {
        if (initialBackfillAttempted || endReached.value) return
        initialBackfillAttempted = true
        viewModelScope.launch {
            val localMessages = messagesFlow.first()
            if (localMessages.size >= PAGE_SIZE) return@launch
            loadHistory(beforeMs = localMessages.minOfOrNull { it.dateCreated })
        }
    }

    /** Screen exit — clears suppression when this chat was the active one. */
    fun onExit() {
        if (activeChatTracker.current.value == chatGuid) {
            activeChatTracker.current.value = null
        }
    }

    override fun onCleared() {
        onExit()
        super.onCleared()
    }

    fun clearTransientError() {
        transientError.value = null
    }

    fun consumeScrollToBottom() {
        pendingScrollToBottom.value = false
    }

    fun sendText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            pendingScrollToBottom.value = true
            outboxRepository.sendText(chatGuid, trimmed)
        }
    }

    fun sendAttachment(uri: Uri) {
        viewModelScope.launch {
            try {
                pendingScrollToBottom.value = true
                outboxRepository.sendAttachment(chatGuid, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                pendingScrollToBottom.value = false
                transientError.value = appContext.getString(R.string.chat_attach_failed)
            }
        }
    }

    fun retry(tempGuid: String) {
        viewModelScope.launch {
            outboxRepository.retry(tempGuid)
        }
    }

    fun ensureDownloaded(attachmentGuid: String) {
        viewModelScope.launch {
            attachmentRepository.ensureDownloaded(attachmentGuid)
        }
    }

    /**
     * Backfill older messages. No-op while a call is in flight or after a short page marked
     * [ChatUiState.endReached]. Uses the oldest local [MessageEntity.dateCreated] as `before`;
     * when there are no local rows yet, fetches the latest page without `before` instead.
     */
    fun loadOlder() {
        val oldest = uiState.value.items
            .mapNotNull { item ->
                when (item) {
                    is ChatUiItem.Bubble -> item.message.dateCreated
                    is ChatUiItem.GroupEvent -> item.dateCreated
                    is ChatUiItem.DaySeparator -> null
                }
            }
            .minOrNull()
        loadHistory(beforeMs = oldest)
    }

    private fun loadHistory(beforeMs: Long?) {
        if (endReached.value) return
        if (loadOlderMutex.isLocked) return
        viewModelScope.launch {
            if (!loadOlderMutex.tryLock()) return@launch
            try {
                if (endReached.value) return@launch
                transientError.value = null
                val count = if (beforeMs == null) {
                    messageRepository.loadLatest(chatGuid, PAGE_SIZE)
                } else {
                    messageRepository.loadOlder(chatGuid, beforeMs, PAGE_SIZE)
                }
                if (count < PAGE_SIZE) {
                    endReached.value = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Leave endReached=false and allow a later enter/retry after reconnect.
                initialBackfillAttempted = false
                transientError.value = appContext.getString(R.string.chat_load_older_failed)
            } finally {
                loadOlderMutex.unlock()
            }
        }
    }

    companion object {
        const val PAGE_SIZE = 50
        const val SMS_GUID_PREFIX = "SMS;"
    }
}

internal fun buildChatItems(
    messagesNewestFirst: List<MessageEntity>,
    attachmentsByMessage: Map<String, List<AttachmentEntity>>,
    contactsByAddress: Map<String, String>,
    nowMs: Long = System.currentTimeMillis(),
    todayLabel: String = "Today",
    yesterdayLabel: String = "Yesterday",
    groupEventCopy: GroupEventCopy = GroupEventCopy(),
): List<ChatUiItem> {
    val runFlags = computeBubbleRunFlags(messagesNewestFirst)
    val withDays = insertDaySeparators(
        messages = messagesNewestFirst,
        nowMs = nowMs,
        todayLabel = todayLabel,
        yesterdayLabel = yesterdayLabel,
    )
    return withDays.map { item ->
        when (item) {
            is ChatTimelineItem.DaySeparator -> ChatUiItem.DaySeparator(
                label = item.label,
                dayEpochDay = item.dayEpochDay,
            )
            is ChatTimelineItem.Message -> {
                val entity = item.entity
                if (entity.itemType != 0) {
                    val sender = resolveGroupEventSenderName(
                        isFromMe = entity.isFromMe,
                        senderAddress = entity.senderAddress,
                        contactsByAddress = contactsByAddress,
                        copy = groupEventCopy,
                    )
                    ChatUiItem.GroupEvent(
                        guid = entity.guid,
                        label = formatGroupEventText(entity, sender, copy = groupEventCopy),
                        dateCreated = entity.dateCreated,
                    )
                } else {
                    val flags = runFlags[entity.guid]
                        ?: BubbleRunFlags(isFirstInRun = true, isLastInRun = true)
                    ChatUiItem.Bubble(
                        message = entity,
                        attachments = attachmentsByMessage[entity.guid].orEmpty(),
                        isFirstInRun = flags.isFirstInRun,
                        isLastInRun = flags.isLastInRun,
                    )
                }
            }
        }
    }
}
