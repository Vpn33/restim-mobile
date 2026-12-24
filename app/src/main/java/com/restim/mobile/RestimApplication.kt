package com.restim.mobile

import android.app.Application
import com.restim.mobile.engine.RestimEngine

/** 应用级单例：持有引擎，使语言切换/界面重建时连接不中断。 */
class RestimApplication : Application() {
    lateinit var engine: RestimEngine
        private set

    override fun onCreate() {
        super.onCreate()
        engine = RestimEngine(this)
    }
}
