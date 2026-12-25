package com.s7monitor.usb

import android.app.Application
import com.s7monitor.usb.data.AppSettings
import com.s7monitor.usb.data.BackupStore
import com.s7monitor.usb.data.MonitorDb
import com.s7monitor.usb.link.MonitorEngine

/** Owns the objects that must outlive a screen: the database and the PLC connection. */
class MonitorApp : Application() {
    lateinit var settings: AppSettings
        private set
    lateinit var db: MonitorDb
        private set
    lateinit var backups: BackupStore
        private set
    lateinit var engine: MonitorEngine
        private set

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        db = MonitorDb(this)
        backups = BackupStore(this)
        engine = MonitorEngine(this, db, settings)
    }

    val versionName: String
        get() = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
}
