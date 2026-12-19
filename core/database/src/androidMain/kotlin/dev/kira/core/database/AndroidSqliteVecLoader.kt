package dev.kira.core.database

/**
 * Optional JNI bridge for the Android NDK `libkira_sqlite_vec.so` shim.
 *
 * When the NDK library is packaged, registers `sqlite-vec` with the already-loaded `libsqlcipher.so` via
 * `sqlite3_auto_extension`. When absent (e.g. standard debug/JVM builds without NDK), returns `false`
 * cleanly so [SqliteVecBackend] transparently falls back to in-memory [VectorIndex].
 */
internal object AndroidSqliteVecLoader {
    private val registered: Boolean by lazy {
        runCatching {
            System.loadLibrary("kira_sqlite_vec")
            nativeRegister() == 0
        }.getOrDefault(false)
    }

    fun tryRegister(): Boolean = registered

    private external fun nativeRegister(): Int
}
