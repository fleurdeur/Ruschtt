#include <jni.h>
#include <cstdint>
#include <exception>
#include <new>
#include <vector>
#include "tracker/tracker.h"

namespace {

void throwJava(JNIEnv* env, const char* type, const char* message) {
    env->ThrowNew(env->FindClass(type), message);
}

struct Handle {
    motion::Tracker tracker;
    std::size_t count;
};

Handle* handleOf(jlong value) { return reinterpret_cast<Handle*>(static_cast<intptr_t>(value)); }

}

extern "C" JNIEXPORT jlong JNICALL
Java_app_absentmotion_media_MotionTracker_nativeCreate(JNIEnv* env, jclass, jdoubleArray points, jint patchRadius, jint searchRadius) {
    const jsize length = points ? env->GetArrayLength(points) : 0;
    if (length < 2 || length % 2 != 0 ||
        static_cast<std::size_t>(length / 2) > motion::maximum_points) {
        throwJava(env, "java/lang/IllegalArgumentException", "The tracker needs one to sixty-four points");
        return 0;
    }
    std::vector<jdouble> xy(static_cast<std::size_t>(length));
    env->GetDoubleArrayRegion(points, 0, length, xy.data());
    if (env->ExceptionCheck()) return 0;
    std::vector<motion::Point> start(static_cast<std::size_t>(length) / 2);
    for (jsize i = 0; i < length / 2; i++) start[static_cast<std::size_t>(i)] = {xy[2 * i], xy[2 * i + 1]};
    motion::Options options;
    options.patch_radius = patchRadius;
    options.search_radius = searchRadius;
    try {
        return reinterpret_cast<intptr_t>(new Handle{motion::Tracker(start.data(), start.size(), options), start.size()});
    } catch (const std::bad_alloc&) {
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to start tracking");
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalArgumentException", e.what());
    }
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_app_absentmotion_media_MotionTracker_nativeTrack(JNIEnv* env, jclass, jlong value, jbyteArray luma, jint width, jint height, jdoubleArray out, jbooleanArray agreed) {
    Handle* handle = handleOf(value);
    if (!handle || !luma || !out || !agreed || width < 1 || height < 1 || width > 16384 || height > 16384 ||
        env->GetArrayLength(luma) < static_cast<int64_t>(width) * height ||
        env->GetArrayLength(out) < static_cast<jsize>(handle->count * 3) ||
        env->GetArrayLength(agreed) < static_cast<jsize>(handle->count)) {
        throwJava(env, "java/lang/IllegalArgumentException", "The tracker needs width x height luma bytes, a result array and a mask array");
        return JNI_FALSE;
    }
    jbyte* pixels = env->GetByteArrayElements(luma, nullptr);
    if (!pixels) return JNI_FALSE;
    motion::Result result;
    try {
        result = handle->tracker.track({reinterpret_cast<const std::uint8_t*>(pixels), width, height, width});
    } catch (const std::bad_alloc&) {
        env->ReleaseByteArrayElements(luma, pixels, JNI_ABORT);
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to track this video");
        return JNI_FALSE;
    } catch (const std::exception& e) {
        env->ReleaseByteArrayElements(luma, pixels, JNI_ABORT);
        throwJava(env, "java/lang/IllegalStateException", e.what());
        return JNI_FALSE;
    }
    env->ReleaseByteArrayElements(luma, pixels, JNI_ABORT);
    jdouble values[motion::maximum_points * 3];
    jboolean bits[motion::maximum_points];
    for (std::size_t i = 0; i < handle->count; i++) {
        values[3 * i] = result.points[i].position.x;
        values[3 * i + 1] = result.points[i].position.y;
        values[3 * i + 2] = result.points[i].confidence;
        bits[i] = (result.mask & (std::uint64_t(1) << i)) != 0 ? JNI_TRUE : JNI_FALSE;
    }
    env->SetDoubleArrayRegion(out, 0, static_cast<jsize>(handle->count * 3), values);
    env->SetBooleanArrayRegion(agreed, 0, static_cast<jsize>(handle->count), bits);
    return result.lost ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_media_MotionTracker_nativeRelease(JNIEnv*, jclass, jlong value) {
    delete handleOf(value);
}
