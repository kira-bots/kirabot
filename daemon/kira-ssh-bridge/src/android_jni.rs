#![cfg(target_os = "android")]

use crate::bootstrap::BootstrapOptions;
use crate::{
    generate_ed25519_keypair, probe_hostkey, shared_runtime, ssh_bootstrap_daemon, ssh_exec,
    ssh_tunnel_start, ssh_tunnel_status, ssh_tunnel_stop, ssh_upload, SshConfig,
};
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;
use zeroize::Zeroizing;

fn ok_envelope<T: serde::Serialize>(value: &T) -> String {
    serde_json::json!({ "ok": true, "data": value }).to_string()
}

fn err_envelope(msg: impl ToString) -> String {
    serde_json::json!({ "ok": false, "error": msg.to_string() }).to_string()
}

fn to_jstring(env: &mut JNIEnv, text: &str) -> jstring {
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn read_jstring(env: &mut JNIEnv, value: &JString) -> Result<String, String> {
    env.get_string(value)
        .map(|s| s.into())
        .map_err(|e| format!("JNI string read error: {e}"))
}

#[no_mangle]
pub extern "system" fn Java_dev_kira_integrations_daemon_AndroidJniSshBridge_nativeProbeHostKey(
    mut env: JNIEnv,
    _cls: JClass,
    host: JString,
    port: jint,
) -> jstring {
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let host_str = match read_jstring(&mut env, &host) {
            Ok(s) => s,
            Err(e) => return err_envelope(e),
        };
        let port_u16 = u16::try_from(port).unwrap_or(0);
        match shared_runtime().block_on(probe_hostkey(&host_str, port_u16)) {
            Ok(res) => ok_envelope(&res),
            Err(e) => err_envelope(e),
        }
    }))
    .unwrap_or_else(|_| err_envelope("internal panic in nativeProbeHostKey"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_dev_kira_integrations_daemon_AndroidJniSshBridge_nativeExec(
    mut env: JNIEnv,
    _cls: JClass,
    config_json: JString,
    command: JString,
) -> jstring {
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let cfg_str = match read_jstring(&mut env, &config_json) {
            Ok(s) => Zeroizing::new(s),
            Err(e) => return err_envelope(e),
        };
        let cmd_str = match read_jstring(&mut env, &command) {
            Ok(s) => s,
            Err(e) => return err_envelope(e),
        };
        let cfg: SshConfig = match serde_json::from_str(&cfg_str) {
            Ok(c) => c,
            Err(e) => return err_envelope(format!("invalid config_json: {e}")),
        };
        match shared_runtime().block_on(ssh_exec(&cfg, &cmd_str)) {
            Ok(res) => ok_envelope(&res),
            Err(e) => err_envelope(e),
        }
    }))
    .unwrap_or_else(|_| err_envelope("internal panic in nativeExec"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_dev_kira_integrations_daemon_AndroidJniSshBridge_nativeUpload(
    mut env: JNIEnv,
    _cls: JClass,
    config_json: JString,
    data: JByteArray,
    remote_path: JString,
    mode: jint,
) -> jstring {
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let cfg_str = match read_jstring(&mut env, &config_json) {
            Ok(s) => Zeroizing::new(s),
            Err(e) => return err_envelope(e),
        };
        let path_str = match read_jstring(&mut env, &remote_path) {
            Ok(s) => s,
            Err(e) => return err_envelope(e),
        };
        let bytes = match env.convert_byte_array(data) {
            Ok(b) => b,
            Err(e) => return err_envelope(format!("JNI byte array error: {e}")),
        };
        let cfg: SshConfig = match serde_json::from_str(&cfg_str) {
            Ok(c) => c,
            Err(e) => return err_envelope(format!("invalid config_json: {e}")),
        };
        match shared_runtime().block_on(ssh_upload(&cfg, &bytes, &path_str, mode as u32)) {
            Ok(()) => ok_envelope(&serde_json::json!({})),
            Err(e) => err_envelope(e),
        }
    }))
    .unwrap_or_else(|_| err_envelope("internal panic in nativeUpload"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_dev_kira_integrations_daemon_AndroidJniSshBridge_nativeBootstrapDaemon(
    mut env: JNIEnv,
    _cls: JClass,
    config_json: JString,
    options_json: JString,
) -> jstring {
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let cfg_str = match read_jstring(&mut env, &config_json) {
            Ok(s) => Zeroizing::new(s),
            Err(e) => return err_envelope(e),
        };
        let opts_str = match read_jstring(&mut env, &options_json) {
            Ok(s) => s,
            Err(e) => return err_envelope(e),
        };
        let cfg: SshConfig = match serde_json::from_str(&cfg_str) {
            Ok(c) => c,
            Err(e) => return err_envelope(format!("invalid config_json: {e}")),
        };
        let opts: BootstrapOptions = if opts_str.trim().is_empty() {
            BootstrapOptions::default()
        } else {
            match serde_json::from_str(&opts_str) {
                Ok(o) => o,
                Err(e) => return err_envelope(format!("options_json: {e}")),
            }
        };
        match shared_runtime().block_on(ssh_bootstrap_daemon(&cfg, &opts)) {
            Ok(bundle) => ok_envelope(&bundle),
            Err(e) => err_envelope(e),
        }
    }))
    .unwrap_or_else(|_| err_envelope("internal panic in nativeBootstrapDaemon"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_dev_kira_integrations_daemon_AndroidJniSshBridge_nativeGenerateEd25519Keypair(
    mut env: JNIEnv,
    _cls: JClass,
    comment: JString,
) -> jstring {
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let comment_str = read_jstring(&mut env, &comment).unwrap_or_else(|_| "kira-client".into());
        match generate_ed25519_keypair(&comment_str) {
            Ok(kp) => Zeroizing::new(ok_envelope(&kp)),
            Err(e) => Zeroizing::new(err_envelope(e)),
        }
    }))
    .unwrap_or_else(|_| Zeroizing::new(err_envelope("internal panic in nativeGenerateEd25519Keypair")));
    to_jstring(&mut env, out.as_str())
}

#[no_mangle]
pub extern "system" fn Java_dev_kira_integrations_daemon_AndroidJniSshBridge_nativeTunnelStart(
    mut env: JNIEnv,
    _cls: JClass,
    config_json: JString,
    remote_host: JString,
    remote_port: jint,
) -> jstring {
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let cfg_str = match read_jstring(&mut env, &config_json) {
            Ok(s) => Zeroizing::new(s),
            Err(e) => return err_envelope(e),
        };
        let host_str = match read_jstring(&mut env, &remote_host) {
            Ok(s) => s,
            Err(e) => return err_envelope(e),
        };
        let cfg: SshConfig = match serde_json::from_str(&cfg_str) {
            Ok(c) => c,
            Err(e) => return err_envelope(format!("invalid config_json: {e}")),
        };
        let port_u16 = u16::try_from(remote_port).unwrap_or(0);
        match shared_runtime().block_on(ssh_tunnel_start(&cfg, &host_str, port_u16)) {
            Ok(info) => ok_envelope(&info),
            Err(e) => err_envelope(e),
        }
    }))
    .unwrap_or_else(|_| err_envelope("internal panic in nativeTunnelStart"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_dev_kira_integrations_daemon_AndroidJniSshBridge_nativeTunnelStatus(
    mut env: JNIEnv,
    _cls: JClass,
    tunnel_id: JString,
) -> jint {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let id = match read_jstring(&mut env, &tunnel_id) {
            Ok(s) => s,
            Err(_) => return 0,
        };
        if ssh_tunnel_status(&id) { 1 } else { 0 }
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_dev_kira_integrations_daemon_AndroidJniSshBridge_nativeTunnelStop(
    mut env: JNIEnv,
    _cls: JClass,
    tunnel_id: JString,
) -> jint {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let id = match read_jstring(&mut env, &tunnel_id) {
            Ok(s) => s,
            Err(_) => return -1,
        };
        if ssh_tunnel_stop(&id) { 0 } else { -1 }
    }))
    .unwrap_or(-1)
}
