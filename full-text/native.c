#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "quickjs.h"

typedef struct {
    JNIEnv *env;
    jobject bridge;
    jmethodID dispatch;
} HostCall;

static JSValue call_android(JSContext *context, JSValueConst this_value, int argc, JSValueConst *argv) {
    HostCall *host = JS_GetContextOpaque(context);
    if (host == NULL || argc != 2) return JS_ThrowTypeError(context, "Invalid host call");
    JNIEnv *env = host->env;
    const char *name = JS_ToCString(context, argv[0]);
    size_t size;
    const char *json = JS_ToCStringLen(context, &size, argv[1]);
    if (name == NULL || json == NULL || size > 8 * 1024 * 1024) {
        if (name != NULL) JS_FreeCString(context, name);
        if (json != NULL) JS_FreeCString(context, json);
        return JS_ThrowTypeError(context, "Invalid host arguments");
    }
    jstring operation = (*env)->NewStringUTF(env, name);
    jbyteArray params = (*env)->NewByteArray(env, (jsize) size);
    if (params != NULL) (*env)->SetByteArrayRegion(env, params, 0, (jsize) size, (const jbyte *) json);
    JS_FreeCString(context, name);
    JS_FreeCString(context, json);
    jbyteArray response = NULL;
    if (operation != NULL && params != NULL && !(*env)->ExceptionCheck(env)) {
        response = (*env)->CallObjectMethod(env, host->bridge, host->dispatch, operation, params);
    }
    if (operation != NULL) (*env)->DeleteLocalRef(env, operation);
    if (params != NULL) (*env)->DeleteLocalRef(env, params);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (response == NULL) return JS_ThrowInternalError(context, "Host call failed");
    jsize length = (*env)->GetArrayLength(env, response);
    jbyte *bytes = (*env)->GetByteArrayElements(env, response, NULL);
    if (bytes == NULL) {
        (*env)->DeleteLocalRef(env, response);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return JS_ThrowOutOfMemory(context);
    }
    JSValue result = JS_NewStringLen(context, (const char *) bytes, length);
    (*env)->ReleaseByteArrayElements(env, response, bytes, JNI_ABORT);
    (*env)->DeleteLocalRef(env, response);
    return result;
}

JNIEXPORT jlong JNICALL Java_io_paper_reader_BuiltInText_create(JNIEnv *env, jclass type) {
    JSRuntime *runtime = JS_NewRuntime();
    if (runtime == NULL) return 0;
    JS_SetMemoryLimit(runtime, 32 * 1024 * 1024);
    JS_SetMaxStackSize(runtime, 1024 * 1024);
    JSContext *context = JS_NewContext(runtime);
    if (context == NULL) {
        JS_FreeRuntime(runtime);
        return 0;
    }
    JSValue global = JS_GetGlobalObject(context);
    JS_SetPropertyStr(context, global, "paperJava", JS_NewCFunction(context, call_android, "paperJava", 2));
    JS_FreeValue(context, global);
    return (jlong) (intptr_t) context;
}

JNIEXPORT jboolean JNICALL Java_io_paper_reader_BuiltInText_evaluate(
        JNIEnv *env, jclass type, jlong handle, jbyteArray input, jobject bridge) {
    JSContext *context = (JSContext *) (intptr_t) handle;
    jsize length = (*env)->GetArrayLength(env, input);
    char *script = malloc((size_t) length + 1);
    if (script == NULL) return JNI_FALSE;
    (*env)->GetByteArrayRegion(env, input, 0, length, (jbyte *) script);
    script[length] = '\0';
    jclass klass = (*env)->GetObjectClass(env, bridge);
    HostCall host = { env, bridge, (*env)->GetMethodID(env, klass, "dispatch", "(Ljava/lang/String;[B)[B") };
    (*env)->DeleteLocalRef(env, klass);
    if (host.dispatch == NULL) {
        free(script);
        return JNI_FALSE;
    }
    JS_SetContextOpaque(context, &host);
    JSValue result = JS_Eval(context, script, (size_t) length, "paper-source.js", JS_EVAL_TYPE_GLOBAL);
    free(script);
    int ok = !JS_IsException(result);
    JS_FreeValue(context, result);
    JSContext *job_context = context;
    int jobs = 0;
    int pending;
    while (ok && (pending = JS_ExecutePendingJob(JS_GetRuntime(context), &job_context)) != 0) {
        if (pending < 0 || ++jobs > 4096) ok = 0;
    }
    if (!ok) {
        JSValue error = JS_GetException(job_context);
        JS_FreeValue(job_context, error);
    }
    JS_SetContextOpaque(context, NULL);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_io_paper_reader_BuiltInText_destroy(JNIEnv *env, jclass type, jlong handle) {
    JSContext *context = (JSContext *) (intptr_t) handle;
    JSRuntime *runtime = JS_GetRuntime(context);
    JS_FreeContext(context);
    JS_FreeRuntime(runtime);
}
