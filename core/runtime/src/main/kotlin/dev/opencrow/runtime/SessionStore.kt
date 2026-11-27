package dev.opencrow.runtime

import java.util.UUID

/** Durable mapping from an OpenCrow project to its one long-lived dsh session. */
interface SessionStore {
    fun get(projectId: String): String?
    fun put(projectId: String, sessionId: String)
    fun remove(projectId: String)
}

class InMemorySessionStore : SessionStore {
    private val map = mutableMapOf<String, String>()
    override fun get(projectId: String) = map[projectId]
    override fun put(projectId: String, sessionId: String) { map[projectId] = sessionId }
    override fun remove(projectId: String) { map.remove(projectId) }
}

/**
 * Hands out session ids. A project keeps the same id across messages and app
 * restarts. A new id is issued only when the user explicitly starts a new chat.
 */
class SessionRegistry(
    private val store: SessionStore,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /** Returns the project's existing session id and true, or a new one and false. */
    fun sessionFor(projectId: String): Pair<String, Boolean> {
        store.get(projectId)?.let { return it to true }
        return newId().also { store.put(projectId, it) } to false
    }

    /** Explicit "new chat": the only path that starts a cold, uncached session. */
    fun startFresh(projectId: String): String = newId().also { store.put(projectId, it) }
}
