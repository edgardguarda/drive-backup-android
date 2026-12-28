package com.seuapp.backup.data.remote

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * O Drive limita quantos arquivos podem ser criados por segundo. Começa sem freio, espaça os envios de
 * todos quando o Drive reclama e volta a acelerar aos poucos.
 */
class WriteLimiter(private val firstStepMs: Long = 100, private val maxStepMs: Long = 2_000) {
    private val mutex = Mutex()
    private var stepMs = 0.0
    private var nextAt = 0L

    suspend fun await() {
        val wait = mutex.withLock {
            val now = System.nanoTime() / 1_000_000
            val start = maxOf(now, nextAt)
            nextAt = start + stepMs.toLong()
            start - now
        }
        if (wait > 0) delay(wait)
    }

    suspend fun slowDown() = mutex.withLock {
        stepMs = (stepMs * 1.5).coerceIn(firstStepMs.toDouble(), maxStepMs.toDouble())
    }

    suspend fun success() = mutex.withLock {
        stepMs = if (stepMs < 5) 0.0 else stepMs * 0.98
    }
}
