//! 极简 JNI 导出，供 Kotlin `tv.iqtvlite.app.RustBridge` 直接调用。
//!
//! 保留既有 5 个稳定入口（兼容既有测试与契约），并新增 `parseM3uBin` / `parseXmltvFileBin`
//! 零 JSON 紧凑二进制直通入口（直返 `jbyteArray`，大幅降低大源/大 EPG 堆峰值与解析耗时）。

use jni::errors::Error as JniError;
use jni::objects::{JClass, JString};
use jni::sys::{jbyteArray, jstring};
use jni::EnvUnowned;

const JNI_ERR_JSON: &str = r#"{"ok":false,"error":"JNI string error"}"#;

fn finish_jstring(outcome: jni::EnvOutcome<'_, jstring, JniError>) -> jstring {
    match outcome.into_outcome() {
        jni::Outcome::Ok(ptr) => ptr,
        _ => std::ptr::null_mut(),
    }
}

fn finish_jbyte_array(outcome: jni::EnvOutcome<'_, jbyteArray, JniError>) -> jbyteArray {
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
pub extern "system" fn Java_tv_iqtvlite_app_RustBridge_parseM3uBin<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    content: JString<'local>,
    source_id: i64,
) -> jbyteArray {
    let outcome: jni::EnvOutcome<'local, jbyteArray, JniError> = env.with_env(|env| {
        let bytes = match content.try_to_string(env) {
            Ok(s) => crate::bin_codec::parse_m3u_bin(&s, source_id),
            Err(_) => crate::bin_codec::encode_m3u_error("JNI string error"),
        };
        Ok(env.byte_array_from_slice(&bytes)?.into_raw())
    });
    finish_jbyte_array(outcome)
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
pub extern "system" fn Java_tv_iqtvlite_app_RustBridge_parseXmltvFileBin<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    min_end_ms: i64,
) -> jbyteArray {
    let outcome: jni::EnvOutcome<'local, jbyteArray, JniError> = env.with_env(|env| {
        let cutoff = if min_end_ms > 0 {
            Some(min_end_ms / 1000)
        } else {
            None
        };
        let bytes = match path.try_to_string(env) {
            Ok(p) => crate::guide::parse_file_since_bin(&p, cutoff),
            Err(_) => crate::bin_codec::encode_epg_error("JNI string error"),
        };
        Ok(env.byte_array_from_slice(&bytes)?.into_raw())
    });
    finish_jbyte_array(outcome)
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

#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_tv_iqtvlite_app_RustBridge_xtreamToM3u<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    server_url: JString<'local>,
    username: JString<'local>,
    password: JString<'local>,
    preferred_ext: JString<'local>,
    profile_json: JString<'local>,
    categories_json: JString<'local>,
    streams_json: JString<'local>,
) -> jstring {
    let outcome: jni::EnvOutcome<'local, jstring, JniError> = env.with_env(|env| {
        let json = match (
            server_url.try_to_string(env),
            username.try_to_string(env),
            password.try_to_string(env),
            preferred_ext.try_to_string(env),
            profile_json.try_to_string(env),
            categories_json.try_to_string(env),
            streams_json.try_to_string(env),
        ) {
            (Ok(url), Ok(user), Ok(pass), Ok(ext), Ok(prof), Ok(cats), Ok(streams)) => {
                crate::xtream_bridge::xtream_to_m3u_json(
                    &url, &user, &pass, &ext, &prof, &cats, &streams,
                )
            }
            _ => JNI_ERR_JSON.to_string(),
        };
        Ok(env.new_string(json)?.into_raw())
    });
    finish_jstring(outcome)
}
