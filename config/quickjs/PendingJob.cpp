#include "Context.h"

// The caller owns this open engine and all its jobs on the same thread.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_hilex_runtime_quickjs_JsPendingJobs_executeOneJob(JNIEnv* env, jobject, jlong handle) {
  auto* context = reinterpret_cast<Context*>(handle);
  if (!context) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "QuickJs is closed");
    return JNI_FALSE;
  }
  JSContext* jobContext = nullptr;
  int status = JS_ExecutePendingJob(context->jsRuntime, &jobContext);
  if (status < 0) context->throwJsException(env, JS_EXCEPTION);
  return status > 0 ? JNI_TRUE : JNI_FALSE;
}
