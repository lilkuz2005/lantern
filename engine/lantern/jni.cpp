#include <jni.h>
#include "engine.h"
// Text crosses as UTF-8 bytes: JNI's own strings use a different encoding that breaks on emoji in file names.
static std::string text(JNIEnv* e, jbyteArray a) { std::string s(e->GetArrayLength(a), 0); e->GetByteArrayRegion(a, 0, s.size(), (jbyte*) s.data()); return s; }
static jbyteArray bytes(JNIEnv* e, const std::string& s) { auto a = e->NewByteArray(s.size()); if (a) e->SetByteArrayRegion(a, 0, s.size(), (const jbyte*) s.data()); return a; }
static jbyteArray run(JNIEnv* env, jbyteArray job, jobject cb, std::string (*f)(const std::string&, std::function<void(int, const std::string&)>)) {
    JavaVM* vm; env->GetJavaVM(&vm);
    jobject g = env->NewGlobalRef(cb); jmethodID m = env->GetMethodID(env->GetObjectClass(cb), "onProgress", "(I[B)V");
    auto r = f(text(env, job), [=](int p, const std::string& s) {
        // The engine reports from its own worker threads too.
        JNIEnv* e = nullptr; bool attached = vm->GetEnv((void**) &e, JNI_VERSION_1_6) == JNI_OK;
        if (!attached && vm->AttachCurrentThread(&e, nullptr) != JNI_OK) return;
        auto b = bytes(e, s); if (b) { e->CallVoidMethod(g, m, (jint) p, b); e->DeleteLocalRef(b); } if (e->ExceptionCheck()) e->ExceptionClear();
        if (!attached) vm->DetachCurrentThread();
    });
    env->DeleteGlobalRef(g);
    return bytes(env, r);
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_app_lantern_printer_Engine_slice(JNIEnv* e, jobject, jbyteArray j, jobject cb) { return run(e, j, cb, lantern_slice); }
extern "C" JNIEXPORT jbyteArray JNICALL Java_app_lantern_printer_Engine_prepare(JNIEnv* e, jobject, jbyteArray j, jobject cb) { return run(e, j, cb, lantern_prepare); }
extern "C" JNIEXPORT jbyteArray JNICALL Java_app_lantern_printer_Engine_orient(JNIEnv* e, jobject, jbyteArray j, jobject cb) { return run(e, j, cb, lantern_orient); }
extern "C" JNIEXPORT void JNICALL Java_app_lantern_printer_Engine_cancel(JNIEnv*, jobject) { lantern_cancel(); }
