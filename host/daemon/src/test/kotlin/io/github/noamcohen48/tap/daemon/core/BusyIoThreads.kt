package io.github.noamcohen48.tap.daemon.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch

/** Runs [block] while every IO thread is taken, so that what it launches there is only queued. */
internal suspend fun <T> withBusyIoThreads(block: suspend CoroutineScope.() -> T): T =
    coroutineScope {
        val threads = System.getProperty("kotlinx.coroutines.io.parallelism")?.toInt() ?: maxOf(64, Runtime.getRuntime().availableProcessors())
        val taken = CountDownLatch(threads)
        val release = CountDownLatch(1)
        val blockers = List(threads) { launch(Dispatchers.IO) { taken.countDown(); release.await() } }
        try {
            taken.await()
            block()
        } finally {
            release.countDown()
            blockers.forEach { it.join() }
        }
    }
