#include <windows.h>
#include <jni.h>
#include <jvmti.h>

static jvmtiEventCallbacks callbacks;

static void report(const char* line, DWORD size) {
    DWORD written;
    HANDLE output = GetStdHandle(STD_ERROR_HANDLE);
    if (output != NULL && output != INVALID_HANDLE_VALUE) {
        WriteFile(output, line, size, &written, NULL);
    }
}

// VMStart precedes Java agent premain and its parallel class scanning.
static void JNICALL vmStart(jvmtiEnv* jvmti, JNIEnv* jni) {
    static const char success[] = "[PZOptPreloader] AOT bootstrap initialized ThreadLocalRandom at VMStart\n";
    static const char failure[] = "[PZOptPreloader] AOT bootstrap could not initialize ThreadLocalRandom at VMStart\n";
    jclass random = (*jni)->FindClass(jni, "java/util/concurrent/ThreadLocalRandom");
    jobject instance = NULL;
    if (random != NULL) {
        jmethodID current = (*jni)->GetStaticMethodID(jni, random, "current", "()Ljava/util/concurrent/ThreadLocalRandom;");
        if (current != NULL) instance = (*jni)->CallStaticObjectMethod(jni, random, current);
        (*jni)->DeleteLocalRef(jni, random);
    }
    if ((*jni)->ExceptionCheck(jni)) {
        (*jni)->ExceptionDescribe(jni);
        (*jni)->ExceptionClear(jni);
    }
    if (instance != NULL) {
        (*jni)->DeleteLocalRef(jni, instance);
        report(success, sizeof(success) - 1);
    } else {
        report(failure, sizeof(failure) - 1);
    }
    (*jvmti)->SetEventNotificationMode(jvmti, JVMTI_DISABLE, JVMTI_EVENT_VM_START, NULL);
}

JNIEXPORT jint JNICALL Agent_OnLoad(JavaVM* vm, char* options, void* reserved) {
    jvmtiEnv* jvmti = NULL;
    (void)reserved;
    if (options != NULL && lstrcmpA(options, "recording-foreground") == 0) {
        static const char granted[] = "[PZOptPreloader] AOT recording foreground permission granted\n";
        static const char unavailable[] = "[PZOptPreloader] AOT recording foreground permission unavailable\n";
        // Request the foreground entitlement before HotSpot processes the training classpath.
        // Windows withdraws the grant when subsequent input is directed to a different process.
        if (AllowSetForegroundWindow(GetCurrentProcessId())) {
            report(granted, sizeof(granted) - 1);
        } else {
            report(unavailable, sizeof(unavailable) - 1);
        }
    }
    if ((*vm)->GetEnv(vm, (void**)&jvmti, JVMTI_VERSION_1_2) != JNI_OK) return JNI_ERR;
    callbacks.VMStart = vmStart;
    if ((*jvmti)->SetEventCallbacks(jvmti, &callbacks, sizeof(callbacks)) != JVMTI_ERROR_NONE) return JNI_ERR;
    if ((*jvmti)->SetEventNotificationMode(jvmti, JVMTI_ENABLE, JVMTI_EVENT_VM_START, NULL) != JVMTI_ERROR_NONE) return JNI_ERR;
    return JNI_OK;
}

BOOL WINAPI DllMain(HINSTANCE module, DWORD reason, LPVOID reserved) {
    (void)module;
    (void)reason;
    (void)reserved;
    return TRUE;
}
