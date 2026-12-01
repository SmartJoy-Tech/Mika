package com.wangzan101.mika.core.remote

import com.wangzan101.mika.core.mcp.FakeRemoteTasks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress

class RemoteTaskLogTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 0L
    private fun log(max: Int = RemoteTaskLog.MAX) = RemoteTaskLog(tmp.root.resolve(RemoteTaskLog.FILE), max) { now }

    @Test fun keepsNewestFirstWithinCapAndOncePerTask() {
        val log = log(max = 3)
        for (i in 1..5) { now = i * 1000L; log.record(RemoteTransport.Network, "192.168.1.9", "goal $i", "t$i") }
        log.record(RemoteTransport.Network, "192.168.1.9", "goal 5 again", "t5")
        assertEquals(listOf("t5", "t4", "t3"), log.list().map { it.taskId })
        // 重新打开文件读到的一样
        assertEquals(listOf("goal 5", "goal 4", "goal 3"), log(max = 3).list().map { it.summary })
        log.clear()
        assertTrue(log.list().isEmpty())
    }

    @Test fun summaryIsRedactedAndShort() {
        val s = RemoteTaskLog.summary("use key sk-abcdefghijklmnopqrstuvwxyz " + "x".repeat(500))
        assertTrue(s, !s.contains("sk-abcdefghijklmnop"))
        assertTrue(s.length <= RemoteTaskLog.SUMMARY_CHARS + 1)
    }

    @Test fun startingATaskOverTheProtocolRecordsTransportAndSource() {
        val log = log()
        val endpoints = RemoteEndpoints(FakeRemoteTasks(), "test", log = log)
        fun run(goal: String, remote: InetAddress, owner: String, source: String = remote.hostAddress!!) {
            val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"mika_run_task","arguments":{"goal":"$goal"}}}"""
            endpoints.handle(HttpRequest("POST", "/mcp", mapOf("content-type" to "application/json"), body.toByteArray(), remote, source = source).ownedBy(owner))
        }
        run("open settings", InetAddress.getByName("192.168.1.20"), "owner-a")
        run("check mail", InetAddress.getLoopbackAddress(), RemoteOwnership.USB)
        run("call mom", InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0)), "owner-a", source = "relay|203.0.113.5")
        val entries = log.list()
        assertEquals(listOf("call mom", "check mail", "open settings"), entries.map { it.summary })
        assertEquals(listOf(RemoteTransport.Relay, RemoteTransport.Usb, RemoteTransport.Network), entries.map { it.transport })
        assertEquals(listOf("203.0.113.5", "", "192.168.1.20"), entries.map { it.source })
    }
}
