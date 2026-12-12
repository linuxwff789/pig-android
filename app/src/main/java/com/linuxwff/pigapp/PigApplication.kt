package com.linuxwff.pigapp

import android.app.Application

/**
 * Loads the interface language before anything can show text: services,
 * notifications and the launcher path run before the Activity creates the
 * ViewModel, and they must already resolve the right table.
 */
class PigApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        I18n.init(this)
    }
}
