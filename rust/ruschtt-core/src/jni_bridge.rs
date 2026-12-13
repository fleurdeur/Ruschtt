//! JNI bridge for `app.absentmotion.engine.RuschttRust` (Kotlin object with
//! `@JvmStatic` externals). Method names/signature must stay in sync with
//! `android/src/main/kotlin/app/absentmotion/engine/RuschttRust.kt`.

use jni::objects::{JClass, JFloatArray, JString};
use jni::sys::{jfloat, jfloatarray, jstring};
use jni::JNIEnv;

use crate::{easing, speed_curve, CORE_VERSION};

#[no_mangle]
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeEase(
    mut env: JNIEnv,
    _class: JClass,
    easing: JString,
    us: JFloatArray,
) -> jfloatarray {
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
    mut env: JNIEnv,
    _class: JClass,
) -> jfloatarray {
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
pub extern "system" fn Java_app_absentmotion_engine_RuschttRust_nativeVersion(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    match env.new_string(CORE_VERSION) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
