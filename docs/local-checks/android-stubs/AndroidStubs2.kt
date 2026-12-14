package android.app
open class Application : android.content.Context() {
    override val filesDir: java.io.File get() = TODO()
    override val contentResolver: android.content.ContentResolver get() = TODO()
    override fun <T> getSystemService(cls: Class<T>): T = TODO()
    override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences = TODO()
}
class ActivityManager {
    class MemoryInfo { @JvmField var availMem: Long = 0 }
    fun getMemoryInfo(mi: MemoryInfo) { mi.availMem = Long.MAX_VALUE / 4 }
}
