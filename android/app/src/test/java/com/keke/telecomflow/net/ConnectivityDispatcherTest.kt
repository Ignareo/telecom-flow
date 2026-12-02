package com.keke.telecomflow.net

import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * S14 的进程存活面：回连回调 → 一次 `CONNECTIVITY` 请求；抖动被合并；异常后能恢复。
 *
 * 进程死亡面（无回调、等下一次 alarm）属真机/生命周期断言，见 IMPLEMENTATION §4.5 与 §9.2。
 */
class ConnectivityDispatcherTest {

    @Test
    fun repeatedCallbacks_whileInFlight_requestOnlyOnce() = runBlocking {
        val calls = AtomicInteger()
        val merged = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dispatcher = ConnectivityDispatcher(
            scope = scope,
            request = { trigger ->
                assertEquals(Trigger.CONNECTIVITY, trigger)
                calls.incrementAndGet()
                started.complete(Unit)
                release.await()
                finished.complete(Unit)
            },
            onMerged = { merged.incrementAndGet() },
        )

        dispatcher.onAvailable()
        withTimeout(2_000) { started.await() }
        assertTrue(dispatcher.inFlight)

        dispatcher.onAvailable()   // 在途：合并
        dispatcher.onAvailable()   // 在途：合并
        assertEquals(1, calls.get())
        assertEquals(2, merged.get())

        release.complete(Unit)
        withTimeout(2_000) { finished.await() }

        // 上一次出队后，新的一次回连可以再次触发
        dispatcher.onAvailable()
        withTimeout(2_000) {
            while (calls.get() < 2) {
                kotlinx.coroutines.delay(5)
            }
        }
        assertEquals(2, calls.get())
    }

    @Test
    fun failure_doesNotLeaveTheGateStuck_andIsReportedNotThrown() = runBlocking {
        val calls = AtomicInteger()
        val failures = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dispatcher = ConnectivityDispatcher(
            scope = scope,
            request = { _ ->
                calls.incrementAndGet()
                if (calls.get() == 1) throw IllegalStateException("boom")
            },
            onFailure = { failures.incrementAndGet() },
        )

        dispatcher.onAvailable()
        withTimeout(2_000) {
            while (dispatcher.inFlight) {
                kotlinx.coroutines.delay(5)
            }
        }
        dispatcher.onAvailable()
        withTimeout(2_000) {
            while (calls.get() < 2) {
                kotlinx.coroutines.delay(5)
            }
        }
        assertEquals(2, calls.get())
        assertEquals(1, failures.get())   // 异常被上报，不冒泡成进程崩溃
    }
}
