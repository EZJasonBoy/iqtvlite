//! 极简 JNI 导出，供 Kotlin `tv.iqtvlite.app.RustBridge` 直接调用。
//!
//! 仅保留 Android 实际调用的 5 个接口，直连纯 Rust `&str`（无 `CString` 往返拷贝，
//! 遇嵌入 `\0` 不清空列表），且不再暴露危险的 `freeString` 原始指针释放口。

use jni::errors::Error as JniError;
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::EnvUnowned;

const JNI_ERR_JSON: &str = r#"{"ok":false,"error":"JNI string error"}"#;

fn finish_jstring(outcome: jni::EnvOutcome<'_, jstring, JniError>) -> jstring {
    match outcome.into_outcome() {
        jni::Outcome::Ok(ptr) => ptr,
        _ => std::ptr::null_mut(),
    }
}

fn finish_i64(outcome: jni::EnvOutcome<'_, i64, JniError>) -> i64 {
    match outcome.into_outcome() {
        jni::Outcome::Ok(v) => v,
        _ => 0,
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_tv_iqtvlite_app_RustBridge_version<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
) -> jstring {
    let outcome: jni::EnvOutcome<'local, jstring, JniError> =
        env.with_env(|env| Ok(env.new_string(crate::VERSION_STR)?.into_raw()));
    finish_jstring(outcome)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_tv_iqtvlite_app_RustBridge_parseM3u<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    content: JString<'local>,
    source_id: i64,
) -> jstring {
    let outcome: jni::EnvOutcome<'local, jstring, JniError> = env.with_env(|env| {
        let json = match content.try_to_string(env) {
            Ok(s) => crate::parse_m3u_json(&s, source_id),
            Err(_) => JNI_ERR_JSON.to_string(),
        };
        Ok(env.new_string(json)?.into_raw())
    });
    finish_jstring(outcome)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_tv_iqtvlite_app_RustBridge_parseXmltvFile<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jstring {
    let outcome: jni::EnvOutcome<'local, jstring, JniError> = env.with_env(|env| {
        let json = match path.try_to_string(env) {
            Ok(p) => crate::guide::parse_file(&p).to_string(),
            Err(_) => JNI_ERR_JSON.to_string(),
        };
        Ok(env.new_string(json)?.into_raw())
    });
    finish_jstring(outcome)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_tv_iqtvlite_app_RustBridge_parseXmltvFileSince<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    min_end_ms: i64,
) -> jstring {
    let outcome: jni::EnvOutcome<'local, jstring, JniError> = env.with_env(|env| {
        let cutoff = if min_end_ms > 0 {
            Some(min_end_ms / 1000)
        } else {
            None
        };
        let json = match path.try_to_string(env) {
            Ok(p) => crate::guide::parse_file_since(&p, cutoff).to_string(),
            Err(_) => JNI_ERR_JSON.to_string(),
        };
        Ok(env.new_string(json)?.into_raw())
    });
    finish_jstring(outcome)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_tv_iqtvlite_app_RustBridge_stableId<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    source_id: i64,
    key: JString<'local>,
) -> i64 {
    let outcome: jni::EnvOutcome<'local, i64, JniError> = env.with_env(|env| {
        let s = key.try_to_string(env)?;
        Ok(crate::stable_id_rust(source_id, &s))
    });
    finish_i64(outcome)
}
