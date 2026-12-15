//! JNI bridge for `app.absentmotion.engine.RuschttRust` (Kotlin object with
//! `@JvmStatic` externals). Method names/signature must stay in sync with
//! `android/src/main/kotlin/app/absentmotion/engine/RuschttRust.kt`.

use jni::objects::{JClass, JFloatArray, JIntArray, JString, ReleaseMode};
use jni::sys::{jboolean, jint, jfloat, jfloatArray, jlong, jstring};
use jni::JNIEnv;

use crate::{audio_dsp, easing, speed_curve, textanim, CORE_VERSION};

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeEase(
    mut env: JNIEnv,
    _class: JClass,
    easing: JString,
    us: JFloatArray,
) -> jfloatArray {
    let easing: String = match env.get_string(&easing) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let len = match env.get_array_length(&us) {
        Ok(n) => n as usize,
        Err(_) => return std::ptr::null_mut(),
    };
    let mut buf = vec![0.0f32; len];
    if env.get_float_array_region(&us, 0, &mut buf).is_err() {
        return std::ptr::null_mut();
    }
    let out = easing::ease_many(&easing, &buf);
    match env.new_float_array(out.len() as i32) {
        Ok(arr) => {
            if env.set_float_array_region(&arr, 0, &out).is_ok() {
                arr.into_raw()
            } else {
                std::ptr::null_mut()
            }
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeEaseOne(
    mut env: JNIEnv,
    _class: JClass,
    easing: JString,
    u: jfloat,
) -> jfloat {
    let easing: String = match env.get_string(&easing) {
        Ok(s) => s.into(),
        Err(_) => return u,
    };
    easing::ease(&easing::parse_easing(&easing), u)
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeCurveHeight(
    _env: JNIEnv,
    _class: JClass,
    speed: jfloat,
) -> jfloat {
    speed_curve::curve_height(speed)
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeCurveSpeed(
    _env: JNIEnv,
    _class: JClass,
    height: jfloat,
) -> jfloat {
    speed_curve::curve_speed(height)
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeSpeedTicks(
    env: JNIEnv,
    _class: JClass,
) -> jfloatArray {
    let ticks = speed_curve::speed_ticks();
    match env.new_float_array(ticks.len() as i32) {
        Ok(arr) => {
            if env.set_float_array_region(&arr, 0, &ticks).is_ok() {
                arr.into_raw()
            } else {
                std::ptr::null_mut()
            }
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeBlipTimes(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
    speed: jfloat,
    pause: jfloat,
    every: jni::sys::jint,
) -> jfloatArray {
    let text: String = match env.get_string(&text) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let times = textanim::blip_times(text.as_bytes(), speed, pause, every);
    match env.new_float_array(times.len() as i32) {
        Ok(arr) => {
            if env.set_float_array_region(&arr, 0, &times).is_ok() {
                arr.into_raw()
            } else {
                std::ptr::null_mut()
            }
        }
        Err(_) => std::ptr::null_mut(),
    }
}

// ---- audio DSP rack (port of audio_fx_jni.cpp semantics) ------------------
// Handles are Box<Rack> pointers owned by the Rust side until nativeAudioDestroy.

fn rack_mut(handle: jlong) -> Option<&'static mut audio_dsp::Rack> {
    if handle == 0 {
        return None;
    }
    // SAFETY: handles are created by nativeAudioCreate below and stay valid
    // until nativeAudioDestroy; Kotlin only passes back handles it received.
    Some(unsafe { &mut *(handle as *mut audio_dsp::Rack) })
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeAudioCreate(
    mut env: JNIEnv,
    _class: JClass,
    kinds: JIntArray,
    rate: jint,
    max_block: jint,
) -> jlong {
    let len = match env.get_array_length(&kinds) {
        Ok(n) if n > 0 => n as usize,
        _ => return 0,
    };
    let mut buf = vec![0i32; len];
    if env.get_int_array_region(&kinds, 0, &mut buf).is_err() {
        return 0;
    }
    match audio_dsp::Rack::create(&buf, rate, max_block) {
        Some(rack) => Box::into_raw(Box::new(rack)) as jlong,
        None => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeAudioSet(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    values: JFloatArray,
) -> jboolean {
    let Some(rack) = rack_mut(handle) else { return 0 };
    let len = match env.get_array_length(&values) {
        Ok(n) => n as usize,
        Err(_) => return 0,
    };
    let mut buf = vec![0.0f32; len];
    if env.get_float_array_region(&values, 0, &mut buf).is_err() {
        return 0;
    }
    if rack.set(&buf) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeAudioProcess(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    data: JFloatArray,
    frames: jint,
) {
    let Some(rack) = rack_mut(handle) else { return };
    if frames <= 0 {
        return;
    }
    // Zero-copy when the VM pins the array (typical on Android); otherwise
    // the guard copies once and copies back on drop. Either way this avoids
    // the previous per-block Vec allocation + two explicit region copies.
    let mut elements = match unsafe { env.get_array_elements::<f32>(&data, ReleaseMode::CopyBack) } {
        Ok(e) => e,
        Err(_) => return,
    };
    rack.process(&mut elements, frames);
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeAudioReset(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(rack) = rack_mut(handle) {
        rack.reset();
    }
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeAudioLatency(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    match rack_mut(handle) {
        Some(rack) => rack.latency(),
        None => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeAudioDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        // SAFETY: handle comes from nativeAudioCreate and is destroyed once.
        drop(unsafe { Box::from_raw(handle as *mut audio_dsp::Rack) });
    }
}

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    match env.new_string(CORE_VERSION) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
