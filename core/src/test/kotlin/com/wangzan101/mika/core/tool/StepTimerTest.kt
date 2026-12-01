package com.wangzan101.mika.core.tool

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StepTimerTest {
    /** 等待套等待只量外层;没装计时器时照常执行、什么也不记;子步装自己的,不记进外层。 */
    @Test fun nestedSettleCountedOnceAndInnerTimerShadowsOuter() = runBlocking {
        val outer = StepTimer()
        val inner = StepTimer()
        assertEquals(7, StepTimer.settle { 7 })
        withContext(outer) {
            StepTimer.settle { Thread.sleep(30); StepTimer.settle { Thread.sleep(30) } }
            StepTimer.typing { Thread.sleep(20) }
            withContext(inner) { StepTimer.settle { Thread.sleep(40) } }
        }
        assertTrue(outer.settleMs in 60..150)
        assertTrue(outer.typeMs >= 20)
        assertTrue(inner.settleMs >= 40)
        assertEquals(0L, inner.typeMs)
    }

    /** 各项互不重叠:等界面里的读屏只算等界面,单独的读屏、截图、认字、动作各记各的。 */
    @Test fun partsDoNotOverlap() = runBlocking {
        val t = StepTimer()
        withContext(t) {
            StepTimer.settle { Thread.sleep(30); StepTimer.measure(StepTimer.Part.Read) { Thread.sleep(30) } }
            StepTimer.measure(StepTimer.Part.Read) { Thread.sleep(20) }
            StepTimer.measure(StepTimer.Part.Shot) { Thread.sleep(20) }
            StepTimer.measure(StepTimer.Part.Ocr) { Thread.sleep(20) }
            StepTimer.measure(StepTimer.Part.Gesture) { Thread.sleep(20) }
        }
        assertTrue(t.settleMs >= 60)
        assertTrue(t.ms(StepTimer.Part.Read) in 20..55)
        for (p in listOf(StepTimer.Part.Shot, StepTimer.Part.Ocr, StepTimer.Part.Gesture)) assertTrue(t.ms(p) >= 20)
    }
}
