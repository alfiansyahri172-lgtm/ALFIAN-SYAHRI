//! Bridge JNI minimal antara Kotlin (`com.example.ultralightrecorder.jni.RustCoreBridge`)
//! dan core native Rust. Tidak ada frame video yang dikirim melalui JNI.

pub mod buffer;
pub mod config;
pub mod error;
pub mod session;

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::slice;
use std::sync::Mutex;

use jni::objects::{JByteBuffer, JClass, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::buffer::mix_pcm16_clamped;
use crate::config::{format_file_name, RecordingConfig};
use crate::error::CoreErrorCode;
use crate::session::{Session, SessionState};

fn with_session<R>(handle: jlong, f: impl FnOnce(&mut Session) -> R) -> Option<R> {
    if handle == 0 {
        return None;
    }
    let ptr = handle as *const Mutex<Session>;
    // Safety: handle hanya berasal dari nativeCreateSession dan belum dihancurkan oleh nativeDestroySession.
    let mutex = unsafe { &*ptr };
    let mut guard = mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    Some(f(&mut guard))
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeCreateSession(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    let result = catch_unwind(|| {
        let boxed = Box::new(Mutex::new(Session::new()));
        Box::into_raw(boxed) as jlong
    });
    result.unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeDestroySession(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(|| {
        let ptr = handle as *mut Mutex<Session>;
        // Safety: Kotlin menjamin handle di-nolkan secara atomik sebelum fungsi ini dipanggil.
        unsafe {
            drop(Box::from_raw(ptr));
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeGetState(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    catch_unwind(|| with_session(handle, |s| s.state() as jint).unwrap_or(SessionState::Idle as jint))
        .unwrap_or(SessionState::Error as jint)
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeTransition(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    target_state: jint,
) -> jint {
    catch_unwind(|| {
        let Some(next) = SessionState::from_i32(target_state) else {
            return CoreErrorCode::InvalidStateTransition as jint;
        };
        with_session(handle, |s| s.transition_to(next) as jint)
            .unwrap_or(CoreErrorCode::NullSessionHandle as jint)
    })
    .unwrap_or(CoreErrorCode::InternalPanic as jint)
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeResetClock(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start_ns: jlong,
) {
    let _ = catch_unwind(|| {
        let _ = with_session(handle, |s| s.reset_clock(start_ns));
    });
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeRecordPause(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    now_ns: jlong,
) -> jboolean {
    let ok = catch_unwind(|| with_session(handle, |s| s.record_pause(now_ns)).unwrap_or(false))
        .unwrap_or(false);
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeRecordResume(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    now_ns: jlong,
) -> jboolean {
    let ok = catch_unwind(|| with_session(handle, |s| s.record_resume(now_ns)).unwrap_or(false))
        .unwrap_or(false);
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeGetTotalPausedUs(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jlong {
    catch_unwind(|| with_session(handle, |s| s.total_paused_us()).unwrap_or(0)).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeGetEffectiveDurationMs(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    now_ns: jlong,
) -> jlong {
    catch_unwind(|| with_session(handle, |s| s.effective_duration_ms(now_ns)).unwrap_or(0))
        .unwrap_or(0)
}

#[allow(clippy::too_many_arguments)]
#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeValidateConfig(
    _env: JNIEnv,
    _class: JClass,
    width: jint,
    height: jint,
    fps: jint,
    video_bitrate_bps: jint,
    audio_sample_rate: jint,
    audio_channels: jint,
    audio_bitrate_bps: jint,
    keyframe_interval_sec: jint,
    max_duration_sec: jint,
    max_file_size_mb: jint,
) -> jint {
    let cfg = RecordingConfig {
        width,
        height,
        fps,
        video_bitrate_bps,
        audio_sample_rate,
        audio_channels,
        audio_bitrate_bps,
        keyframe_interval_sec,
        max_duration_sec,
        max_file_size_mb,
    };
    catch_unwind(|| cfg.validate() as jint).unwrap_or(CoreErrorCode::InternalPanic as jint)
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeFormatFileName(
    mut env: JNIEnv,
    _class: JClass,
    pattern: JString,
    timestamp: JString,
    width: jint,
    height: jint,
    fps: jint,
    codec: JString,
) -> jstring {
    let formatted = catch_unwind(AssertUnwindSafe(|| {
        let p: String = env
            .get_string(&pattern)
            .map(|s| s.into())
            .unwrap_or_default();
        let ts: String = env
            .get_string(&timestamp)
            .map(|s| s.into())
            .unwrap_or_default();
        let c: String = env
            .get_string(&codec)
            .map(|s| s.into())
            .unwrap_or_default();
        format_file_name(&p, &ts, width, height, fps, &c)
    }))
    .unwrap_or_else(|_| "ULR_recording".to_string());

    env.new_string(formatted)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeErrorMessage(
    env: JNIEnv,
    _class: JClass,
    code: jint,
    lang_code: JString,
) -> jstring {
    let mut env = env;
    let lang: String = env
        .get_string(&lang_code)
        .map(|s| s.into())
        .unwrap_or_else(|_| "id".to_string());
    let msg = CoreErrorCode::from_i32(code)
        .unwrap_or(CoreErrorCode::InternalPanic)
        .message(&lang);
    env.new_string(msg)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_example_ultralightrecorder_jni_RustCoreBridge_nativeMixPcm16Into(
    env: JNIEnv,
    _class: JClass,
    mic_buffer: JByteBuffer,
    internal_buffer: JByteBuffer,
    out_buffer: JByteBuffer,
    byte_count: jint,
    mic_gain: jfloat,
    internal_gain: jfloat,
) -> jint {
    if byte_count <= 0 {
        return 0;
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Ok(mic_ptr) = env.get_direct_buffer_address(&mic_buffer) else {
            return -1;
        };
        let Ok(mic_cap) = env.get_direct_buffer_capacity(&mic_buffer) else {
            return -1;
        };
        let Ok(int_ptr) = env.get_direct_buffer_address(&internal_buffer) else {
            return -1;
        };
        let Ok(int_cap) = env.get_direct_buffer_capacity(&internal_buffer) else {
            return -1;
        };
        let Ok(out_ptr) = env.get_direct_buffer_address(&out_buffer) else {
            return -1;
        };
        let Ok(out_cap) = env.get_direct_buffer_capacity(&out_buffer) else {
            return -1;
        };

        // Safety: pointer berasal dari ByteBuffer direct yang dialokasikan JVM selama panggilan JNI berlangsung.
        let mic_slice = unsafe { slice::from_raw_parts(mic_ptr, mic_cap) };
        let int_slice = unsafe { slice::from_raw_parts(int_ptr, int_cap) };
        let out_slice = unsafe { slice::from_raw_parts_mut(out_ptr, out_cap) };

        mix_pcm16_clamped(
            mic_slice,
            int_slice,
            out_slice,
            byte_count as usize,
            mic_gain,
            internal_gain,
        ) as jint
    }));

    result.unwrap_or(-1)
}
