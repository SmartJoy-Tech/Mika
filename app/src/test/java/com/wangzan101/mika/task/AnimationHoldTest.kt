package com.wangzan101.mika.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimationHoldTest {
    private class FakeSettings(vararg start: Pair<String, String?>) : GlobalSettingPort {
        val values = mutableMapOf(*start)
        var failWrites = false
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String?): Boolean {
            if (failWrites) return false
            if (value == null) values.remove(key) else values[key] = value
            return true
        }
    }

    private val w = AnimationHold.KEYS[0]
    private val t = AnimationHold.KEYS[1]
    private val a = AnimationHold.KEYS[2]

    /** 关之前记下原值(没设过的记 null),还原时一项项写回、没设过的删掉,还原完清掉记录。 */
    @Test fun holdSavesOriginalsAndRestoreWritesThemBack() {
        val s = FakeSettings(w to "1.0", t to "0.5")
        val store = MemoryMarker()
        val hold = AnimationHold(s, store)
        assertTrue(hold.hold())
        assertEquals(listOf("0", "0", "0"), AnimationHold.KEYS.map { s.values[it] })
        assertEquals(mapOf(w to "1.0", t to "0.5", a to null), store.load())
        assertTrue(hold.restore())
        assertEquals(mapOf(w to "1.0", t to "0.5"), s.values)
        assertNull(store.load())
    }

    /** 第二个任务也来关:不覆盖第一个记下的原值。 */
    @Test fun secondHoldKeepsFirstOriginals() {
        val s = FakeSettings(w to "1", t to "1", a to "1")
        val store = MemoryMarker()
        AnimationHold(s, store).hold()
        AnimationHold(s, store).hold()
        assertEquals(mapOf(w to "1", t to "1", a to "1"), store.load())
    }

    /** 用户本来就全关着:不记、不动,还原时也不碰。 */
    @Test fun alreadyOffIsLeftAlone() {
        val s = FakeSettings(w to "0", t to "0.0", a to "0")
        val store = MemoryMarker()
        val hold = AnimationHold(s, store)
        assertTrue(hold.hold())
        assertNull(store.load())
        assertFalse(hold.holding)
        assertTrue(hold.restore())
    }

    /** 写不回去的留在记录里下次再试;用户在任务期间自己改过的不动。 */
    @Test fun failedRestoreStaysForLaterAndUserChangesWin() {
        val s = FakeSettings(w to "1", t to "1", a to "1")
        val store = MemoryMarker()
        val hold = AnimationHold(s, store)
        hold.hold()
        s.values[w] = "1.5"
        s.failWrites = true
        assertFalse(hold.restore())
        assertEquals(mapOf(t to "1", a to "1"), store.load())
        s.failWrites = false
        assertTrue(hold.restore())
        assertEquals(mapOf(w to "1.5", t to "1", a to "1"), s.values)
        assertNull(store.load())
    }
}
