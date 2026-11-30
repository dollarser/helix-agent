#include "Context.h"

// Linked into the experiment's rebuild of Zipline, using the matching Context definition.
// The Java owner calls this synchronously before closing its engine.
extern "C" JNIEXPORT jint JNICALL Java_QuickJsAsyncProbe_executeOneJob(
    JNIEnv* env, jclass, jlong handle) {
  auto* context = reinterpret_cast<Context*>(handle);
  if (!context) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "QuickJs is closed");
    return -1;
  }
  JSContext* jobContext = nullptr;
  const int status = JS_ExecutePendingJob(context->jsRuntime, &jobContext);
  if (status < 0) {
    JS_FreeValue(jobContext, JS_GetException(jobContext));
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "QuickJS pending job failed");
  }
  return status;
}
