package com.restim.mobile

import android.app.Application
import com.restim.mobile.engine.RestimEngine
import com.restim.mobile.web.WebControlServer

/** 应用级单例：持有引擎，使语言切换/界面重建时连接不中断。 */
class RestimApplication : Application() {
    lateinit var engine: RestimEngine
        private set
    lateinit var webServer: WebControlServer
        private set

    override fun onCreate() {
        super.onCreate()
        engine = RestimEngine(this)
        webServer = WebControlServer(engine)
        webServer.start()
    }
}
