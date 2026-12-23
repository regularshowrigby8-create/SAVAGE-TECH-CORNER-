package android.content

/**
 * JVM stub for the live-test harness only: the exact surface
 * LibraryStore compiles against. The harness never instantiates
 * LibraryStore (it only needs the type present for NativeServers /
 * ServerRegistry to compile), so no behaviour is required.
 */
interface SharedPreferences {
    fun getString(key: String, defValue: String?): String?
    fun getLong(key: String, defValue: Long): Long
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putLong(key: String, value: Long): Editor
        fun remove(key: String): Editor
        fun apply()
    }
}
