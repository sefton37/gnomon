package ai.talkingrock.gnomon

import android.app.Application

/**
 * The application object. It runs before any activity or service, so a crash at boot (the listener service starting
 * with no screen) is caught too. It is not a component the system can start from outside.
 */
class GnomonApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Diag.init(this)
        // The crash handler records a message-free trace, then hands the crash on to the system's own handler.
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler(Thread.getDefaultUncaughtExceptionHandler()) { Diag.writeCrash(it) })
        Diag.record(Ev.APP_START)
        Thread({ Diag.readSystemExits(this) }, "gnomon-exit-history").start()
    }
}
