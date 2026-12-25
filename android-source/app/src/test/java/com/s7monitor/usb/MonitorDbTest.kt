package com.s7monitor.usb

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.s7monitor.core.adapter.BusSpeed
import com.s7monitor.core.history.EventCategory
import com.s7monitor.core.history.PlcEvent
import com.s7monitor.usb.data.EventFilter
import com.s7monitor.usb.data.MonitorDb
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class MonitorDbTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun event(time: Long, address: String, plc: Long = 1, category: EventCategory = EventCategory.INPUT) =
        PlcEvent(time, plc, "PLC $plc", category, address, "0", "1", "100% _ok")

    @Test fun historySurvivesReopening() {
        MonitorDb(context).use { it.add(listOf(event(10, "I0.0"), event(20, "I0.1"))) }
        MonitorDb(context).use { db ->
            assertEquals(listOf("I0.1", "I0.0"), db.latest(EventFilter(), 10).map { it.address })
            assertEquals(listOf(event(10, "I0.0"), event(20, "I0.1")), db.stream(EventFilter()) { it.toList() })
        }
    }

    @Test fun filtersCombine() = MonitorDb(context).use { db ->
        db.add(listOf(event(10, "I0.0"), event(20, "I0.0"), event(30, "Q0.0", category = EventCategory.OUTPUT), event(20, "I0.0", plc = 2)))
        assertEquals(1, db.count(EventFilter(plcId = 1, category = EventCategory.INPUT, text = "i0", from = 15, to = 21)))
        assertEquals(1, db.count(EventFilter(plcId = 1, from = 10, to = 20)))
        assertEquals(4, db.count(EventFilter(text = "0% _")))
        assertEquals(0, db.count(EventFilter(text = "0%ok")))
        assertEquals(listOf("I0.0", "Q0.0"), db.changedAddresses(1))
    }

    @Test fun upgradeKeepsVersionOneHistory() {
        val path = context.getDatabasePath("s7_io_history.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(path, null).use { old ->
            old.execSQL("CREATE TABLE io_history (id INTEGER PRIMARY KEY AUTOINCREMENT, timestamp_ms INTEGER NOT NULL, inputs_hex TEXT NOT NULL, outputs_hex TEXT NOT NULL)")
            old.execSQL("INSERT INTO io_history (timestamp_ms, inputs_hex, outputs_hex) VALUES (5, '01', '02')")
            old.version = 1
        }
        MonitorDb(context).use { db ->
            db.add(listOf(event(10, "I0.0")))
            db.readableDatabase.rawQuery("SELECT inputs_hex FROM io_history", null).use {
                it.moveToFirst()
                assertEquals("01", it.getString(0))
            }
            assertEquals(1, db.count(EventFilter()))
        }
    }

    @Test fun profilesAreEditedAndTheLastOneIsKept() = MonitorDb(context).use { db ->
        val first = db.profiles().single()
        val second = db.save(first.copy(id = 0, name = "B", speed = BusSpeed.KBPS_9_6))
        db.save(first.copy(machine = "Line 1"))
        assertEquals("Line 1", db.profile(first.id).machine)
        assertEquals(BusSpeed.KBPS_9_6, db.profile(second).speed)
        db.deleteProfile(second)
        db.deleteProfile(first.id)
        assertEquals(1, db.profiles().size)
    }
}
