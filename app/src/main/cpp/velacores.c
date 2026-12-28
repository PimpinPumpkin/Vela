// Which cores a thread of our own process may run on (ui/map/MapCores.kt); Android has no Java call for it.
// Built by scripts/build-map-cores.sh with the NDK's compiler; no built library is in the repository.
#define _GNU_SOURCE
#include <errno.h>
#include <jni.h>
#include <sched.h>

// Returns 0, or the error's number.
JNIEXPORT jint JNICALL Java_app_vela_ui_map_MapCores_allow(JNIEnv *env, jclass clazz, jint tid, jlong mask) {
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < 64; i++) if ((mask >> i) & 1) CPU_SET(i, &set);
    return sched_setaffinity(tid, sizeof(set), &set) == 0 ? 0 : errno;
}
