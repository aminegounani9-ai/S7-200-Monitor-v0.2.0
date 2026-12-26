package com.s7monitor.core

import com.s7monitor.core.history.CounterReading
import com.s7monitor.core.history.counterSteps
import com.s7monitor.core.history.estimatedTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CounterStepsTest {
    @Test fun aResetIsNeverCountedAsProduction() {
        val steps = counterSteps(listOf(CounterReading(10, 95_200), CounterReading(20, 95_860), CounterReading(30, 40), CounterReading(40, 100)))
        assertEquals(listOf(660L, null, 60L), steps.map { it.increase })
    }

    @Test fun oneReadingGivesNoProduction() = assertEquals(0, counterSteps(listOf(CounterReading(10, 95_200))).size)

    @Test fun timeIsEstimatedFromTheRate() {
        assertEquals(600_000, estimatedTime(660, 66.0))
        assertThrows(IllegalArgumentException::class.java) { estimatedTime(1, 0.0) }
    }
}
