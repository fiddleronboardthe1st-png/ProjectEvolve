// LOCAL-ONLY minimal stand-ins for Android classes, written by me from memory of the SDK API. Not the real android.jar.
package android.content
abstract class Context {
    abstract val filesDir: java.io.File
    abstract val contentResolver: ContentResolver
    abstract fun <T> getSystemService(cls: Class<T>): T
    abstract fun getSharedPreferences(name: String, mode: Int): SharedPreferences
    companion object { const val MODE_PRIVATE = 0 }
}
abstract class ContentResolver {
    abstract fun query(uri: android.net.Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): android.database.Cursor?
    abstract fun openInputStream(uri: android.net.Uri): java.io.InputStream?
}
interface SharedPreferences {
    fun getInt(key: String, def: Int): Int
    fun getFloat(key: String, def: Float): Float
    fun getString(key: String, def: String?): String?
    fun edit(): Editor
    interface Editor {
        fun putInt(key: String, v: Int): Editor
        fun putFloat(key: String, v: Float): Editor
        fun putString(key: String, v: String?): Editor
        fun remove(key: String): Editor
        fun apply()
    }
}
