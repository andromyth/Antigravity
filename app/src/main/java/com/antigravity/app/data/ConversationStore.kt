package com.antigravity.app.data

data class Conversation(
  val id: Long,
  var title: String,
  var interactionId: String? = null,
  var environmentId: String? = null,
  var status: String = "idle"
)
data class Message(val role: String, val content: String)
data class Step(val index: Int, val type: String?, val state: String, val text: String?)

class ConversationStore {
  private val lock = Any()
  private val conversations = mutableMapOf<Long, Conversation>()
  private val messages = mutableMapOf<Long, MutableList<Message>>()
  private val steps = mutableMapOf<Long, MutableList<Step>>()
  private var nextId = 1L

  suspend fun create(title: String = "New conversation"): Long = synchronized(lock) {
    val id = nextId++
    conversations[id] = Conversation(id = id, title = title)
    messages[id] = mutableListOf()
    steps[id] = mutableListOf()
    id
  }

  suspend fun get(id: Long): Conversation? = synchronized(lock) {
    conversations[id]?.copy()
  }

  suspend fun messages(id: Long): List<Message> = synchronized(lock) {
    messages[id]?.toList() ?: emptyList()
  }

  suspend fun steps(id: Long): List<Step> = synchronized(lock) {
    steps[id]?.toList() ?: emptyList()
  }

  suspend fun addMessage(conversationId: Long, role: String, content: String) {
    synchronized(lock) {
      if (conversationId in conversations) {
        messages.getOrPut(conversationId) { mutableListOf() }.add(Message(role, content))
      }
    }
  }

  suspend fun addStep(conversationId: Long, index: Int, stepType: String?, state: String, text: String?) {
    synchronized(lock) {
      if (conversationId in conversations) {
        steps.getOrPut(conversationId) { mutableListOf() }.add(Step(index, stepType, state, text))
      }
    }
  }

  suspend fun updateConversation(
    id: Long,
    title: String? = null,
    interactionId: String? = null,
    environmentId: String? = null,
    status: String? = null
  ) {
    synchronized(lock) {
      val c = conversations[id] ?: return@synchronized
      title?.let { c.title = it }
      interactionId?.let { c.interactionId = it }
      environmentId?.let { c.environmentId = it }
      status?.let { c.status = it }
    }
  }

  suspend fun delete(id: Long) {
    synchronized(lock) {
      conversations.remove(id)
      messages.remove(id)
      steps.remove(id)
    }
  }
}
