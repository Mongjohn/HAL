package com.evofactory.hal

import fi.iki.elonen.NanoHTTPD
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class EditorRequestRunnerTest {
    @Test fun excessConnectionsAreClosedAndSlotsAreReleasedAfterRequests() {
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        val runner = EditorRequestRunner(2)
        val server = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return newFixedLengthResponse("ok").apply { closeConnection(true) }
            }
        }
        server.setAsyncRunner(runner)
        val sockets = mutableListOf<Socket>()
        fun connect(): Socket = Socket("127.0.0.1", server.listeningPort).also {
            sockets += it
            it.soTimeout = 3000
            it.getOutputStream().write("GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray())
            it.getOutputStream().flush()
        }
        try {
            server.start(3000, true)
            val first = connect()
            val second = connect()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val third = connect()
            assertEquals(-1, third.getInputStream().read())
            assertEquals(2, runner.running.size)
            release.countDown()
            assertTrue(first.getInputStream().readBytes().decodeToString().endsWith("ok"))
            assertTrue(second.getInputStream().readBytes().decodeToString().endsWith("ok"))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (runner.running.isNotEmpty() && System.nanoTime() < deadline) Thread.yield()
            assertTrue(runner.running.isEmpty())
            assertTrue(connect().getInputStream().readBytes().decodeToString().endsWith("ok"))
        } finally {
            release.countDown()
            server.stop()
            sockets.forEach { it.close() }
        }
    }
}
