package com.example.data

import kotlinx.coroutines.flow.Flow

class SessionRepository(private val dao: UsageSessionDao) {
    val allSessions: Flow<List<UsageSession>> = dao.getAllSessions()

    suspend fun insertSession(session: UsageSession): Long {
        return dao.insertSession(session)
    }

    suspend fun closeSession(id: Int, lockTime: Long, durationSeconds: Long) {
        dao.closeSession(id, lockTime, durationSeconds)
    }

    suspend fun updateSessionDuration(id: Int, durationSeconds: Long) {
        dao.updateSessionDuration(id, durationSeconds)
    }

    suspend fun markSessionWarned(id: Int) {
        dao.markSessionWarned(id)
    }

    /**
     * Closes sessions left open by a killed process. The real lock time is
     * unknown, so the last heartbeat duration is kept instead of counting
     * all the time until this restart as usage.
     */
    suspend fun closeOrphanedSessions(endTime: Long) {
        dao.getActiveSessions().forEach { session ->
            val durationSeconds = session.durationSeconds.coerceAtLeast(0L)
            val lockTime = minOf(
                endTime,
                session.unlockTime + durationSeconds * 1_000L
            )
            dao.closeSession(session.id, lockTime, durationSeconds)
        }
    }

    suspend fun deleteAllSessions() {
        dao.deleteAllSessions()
    }
}
