package android.util

/**
 * JVM stub for the live-test harness only. The app's media-layer code
 * calls android.util.Log in failure paths; on the JVM there is no
 * Android runtime, so these discard silently (the harness prints its
 * own progress). Never shipped in the APK.
 */
object Log {
    @JvmStatic fun v(tag: String, msg: String): Int = 0
    @JvmStatic fun v(tag: String, msg: String, tr: Throwable?): Int = 0
    @JvmStatic fun d(tag: String, msg: String): Int = 0
    @JvmStatic fun d(tag: String, msg: String, tr: Throwable?): Int = 0
    @JvmStatic fun i(tag: String, msg: String): Int = 0
    @JvmStatic fun i(tag: String, msg: String, tr: Throwable?): Int = 0
    @JvmStatic fun w(tag: String, msg: String): Int = 0
    @JvmStatic fun w(tag: String, msg: String, tr: Throwable?): Int = 0
    @JvmStatic fun e(tag: String, msg: String): Int = 0
    @JvmStatic fun e(tag: String, msg: String, tr: Throwable?): Int = 0
}
