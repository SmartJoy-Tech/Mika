package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.core.frontdesk.DeskTaskPhase
import com.wangzan101.mika.core.frontdesk.DeskTaskView
import org.junit.Assert.assertEquals
import org.junit.Test

/** 前台派出的每件事挂在第一次派出它的那一轮下面一张卡片,行 key 跟着这份算(自动滚到末尾、跳到卡片都按它数)。 */
class DeskCardsTest {
    private fun view(id: String, state: DeskTaskPhase = DeskTaskPhase.Running) = DeskTaskView(id, "任务 $id", state, null, null)
    private fun ask(goal: String, vararg tasks: String) = Exchange(goal, emptyList(), ExchangeStatus.Done("", null), live = false, deskReply = "好的", deskTasks = tasks.toList())

    @Test fun eachTaskCardSitsUnderTheTurnThatSentIt() {
        val turns = listOf(ask("点咖啡", "a"), ask("查车票", "b", "c"))
        val desk = DeskCards.of(turns, listOf(view("a"), view("b"), view("c", DeskTaskPhase.NeedsYou)))
        assertEquals(
            listOf("u0", "r0", "dt-a", "u1", "r1", "dt-b", "dt-c"),
            chatItemKeys(turns, kept = null, phoneSetupRow = null, hasBlocked = false, desk = desk),
        )
        assertEquals(setOf("a", "b", "c"), desk.carded)
    }

    /** 汇报那一行的第一件是被汇报的那件,卡片还在它原来那一轮;同一件出现两次只挂一次;前台名单上没有的不画。 */
    @Test fun reportsAndRepeatsDoNotDuplicateCards() {
        val report = Exchange("", emptyList(), ExchangeStatus.Done("", null), live = false, deskReply = "办好了", deskTasks = listOf("a", "d"))
        val turns = listOf(ask("点咖啡", "a"), report, ask("再点一杯", "a", "gone"))
        val desk = DeskCards.of(turns, listOf(view("a", DeskTaskPhase.Done), view("d")))
        assertEquals(
            listOf("u0", "r0", "dt-a", "r1", "dt-d", "u2", "r2"),
            chatItemKeys(turns, kept = null, phoneSetupRow = null, hasBlocked = false, desk = desk),
        )
    }
}
