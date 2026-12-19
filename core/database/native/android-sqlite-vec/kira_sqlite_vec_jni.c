/*
 * Android NDK JNI shim for registering statically compiled sqlite-vec with the already-loaded
 * SQLCipher shared library (`libsqlcipher.so`) without enabling dynamic extension loading.
 *
 * Linked with 16 KB page alignment (`-Wl,-z,max-page-size=16384`) for Android 15+ devices.
 */
#include <dlfcn.h>
#include <jni.h>
#include <stddef.h>

typedef int (*kira_sqlite3_auto_extension_fn)(void (*xEntryPoint)(void));

/* Provided by statically compiled sqlite-vec.c (-DSQLITE_CORE -DSQLITE_VEC_STATIC). */
extern int sqlite3_vec_init(void *db, char **pzErrMsg, const void *pApi);

static int kira_android_register_sqlite_vec(void) {
    /* Look up the already-loaded libsqlcipher.so in-process; never load a second SQLite copy. */
    void *handle = dlopen("libsqlcipher.so", RTLD_NOLOAD | RTLD_NOW);
    if (handle == NULL) {
        return -2;
    }
    void *sym = dlsym(handle, "sqlite3_auto_extension");
    if (sym == NULL) {
        return -3;
    }
    kira_sqlite3_auto_extension_fn auto_ext = (kira_sqlite3_auto_extension_fn)sym;
    return auto_ext((void (*)(void))sqlite3_vec_init);
}

JNIEXPORT jint JNICALL
Java_dev_kira_core_database_AndroidSqliteVecLoader_nativeRegister(JNIEnv *env, jobject thiz) {
    (void)env;
    (void)thiz;
    return (jint)kira_android_register_sqlite_vec();
}
