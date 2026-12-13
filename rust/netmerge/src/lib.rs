//! JNI surface of the Rust merge engine. Kotlin's `netmerge.Netmerge` calls the
//! `Native` methods one-for-one, so the Go API stays source-compatible.

mod balancer;
mod limit;
mod outbound;
mod owner;
mod scheduler;
mod tunnel;

use std::os::fd::{FromRawFd, OwnedFd};
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jdouble, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use parking_lot::Mutex;
use serde::Serialize;
use tokio::runtime::Runtime;
use tokio_util::sync::CancellationToken;

use balancer::{Balancer, V6Mode};
use scheduler::{AutoPauser, Nic, Scheduler, SlotStats, MIN_WEIGHT};

struct Engine {
    rt: Runtime,
    sched: Arc<Scheduler>,
    bal: Arc<Balancer>,
    auto_pause: Mutex<AutoPauser>,
    monitor: Mutex<Option<CancellationToken>>,
    tunnel: Mutex<Option<CancellationToken>>,
    last_networks: Mutex<String>,
}

static ENGINE: OnceLock<Engine> = OnceLock::new();

fn engine() -> &'static Engine {
    ENGINE.get_or_init(|| {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("netmerge")
            .enable_all()
            .build()
            .expect("netmerge runtime");
        let sched = Arc::new(Scheduler::new());
        sched.set_auto(true);
        let bal = Arc::new(Balancer::new(sched.clone()));
        Engine {
            rt,
            sched,
            bal,
            auto_pause: Mutex::new(AutoPauser::new()),
            monitor: Mutex::new(None),
            tunnel: Mutex::new(None),
            last_networks: Mutex::new(String::new()),
        }
    })
}

fn start_monitor(engine: &'static Engine) {
    let mut monitor = engine.monitor.lock();
    if monitor.is_some() {
        return;
    }
    let token = CancellationToken::new();
    *monitor = Some(token.clone());
    let sched = engine.sched.clone();
    let handle = engine.rt.handle().clone();
    engine.rt.spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(1));
        interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        loop {
            tokio::select! {
                _ = token.cancelled() => return,
                _ = interval.tick() => {}
            }
            sched.tick();
            for (slot, fam) in sched.probe_due() {
                let sched = sched.clone();
                handle.spawn(async move {
                    let up = outbound::probe(slot.handle(), fam).await;
                    sched.set_state(&slot, fam, up);
                    sched.probe_finished(&slot, fam);
                });
            }
        }
    });
}

#[derive(serde::Deserialize)]
struct NetworkIn {
    name: String,
    handle: String,
    v4: bool,
    v6: bool,
    #[serde(default)]
    weight: f64,
    #[serde(default, rename = "downKbps")]
    down_kbps: f64,
}

fn apply_networks(engine: &Engine, js: &str) -> Result<(), String> {
    let list: Vec<NetworkIn> =
        serde_json::from_str(js).map_err(|e| format!("bad networks: {e}"))?;
    let max_down = list.iter().map(|n| n.down_kbps).fold(0.0f64, f64::max);
    let auto = engine.sched.auto();

    let mut nics = Vec::with_capacity(list.len());
    for n in list {
        let handle = n
            .handle
            .parse::<u64>()
            .map_err(|_| format!("bad network handle {}", n.handle))?;
        let mut weight = n.weight;
        if weight <= 0.0 {
            // Android's link estimate is only a hint, but it is a useful seed.
            // The floor keeps a network that looks slow in the game, so it gets
            // measured instead of never receiving a flow.
            weight = 1.0;
            if auto && max_down > 0.0 && n.down_kbps > 0.0 {
                weight = (n.down_kbps / max_down).max(MIN_WEIGHT);
            }
        }
        nics.push(Nic {
            name: n.name,
            handle,
            v4: n.v4,
            v6: n.v6,
            weight,
        });
    }

    engine.sched.update(&nics);
    engine.sched.close_gone();
    *engine.last_networks.lock() = js.to_string();
    Ok(())
}

fn reapply_networks(engine: &Engine) {
    let js = engine.last_networks.lock().clone();
    if !js.is_empty() {
        if let Err(err) = apply_networks(engine, &js) {
            tracing::warn!("reapply networks: {err}");
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct StatOut {
    name: String,
    state: String,
    state6: String,
    active: i64,
    total: i64,
    failed: i64,
    bytes_in: i64,
    bytes_out: i64,
    rate_in: f64,
    rate_out: f64,
    weight: f64,
    present: bool,
    limit_mbps: f64,
}

fn stats_json(engine: &Engine) -> String {
    let list: Vec<StatOut> = engine
        .sched
        .snapshot()
        .into_iter()
        .map(|s: SlotStats| StatOut {
            name: s.name,
            state: s.state,
            state6: s.state6,
            active: s.active,
            total: s.total,
            failed: s.failed,
            bytes_in: s.bytes_in,
            bytes_out: s.bytes_out,
            rate_in: s.rate_in,
            rate_out: s.rate_out,
            weight: s.weight,
            present: s.present,
            limit_mbps: s.limit_mbps,
        })
        .collect();
    serde_json::to_string(&list).unwrap_or_else(|_| "[]".to_string())
}

fn java_string(env: &mut JNIEnv<'_>, value: JString<'_>) -> Option<String> {
    env.get_string(&value).ok().map(|s| s.into())
}

// --- JNI methods ---------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_start(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    fd: jlong,
    mtu: jlong,
) {
    let Ok(fd) = i32::try_from(fd) else {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            "invalid TUN descriptor",
        );
        return;
    };
    if fd < 0 {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            "invalid TUN descriptor",
        );
        return;
    }
    // Kotlin has already detached this fd. Own it before any fallible runtime
    // setup so both errors and unwinding close it exactly once.
    let owned = unsafe { OwnedFd::from_raw_fd(fd) };
    // A Rust panic must never unwind across the JNI boundary: that is
    // undefined behaviour and aborts the whole app process (the reported
    // force close). Catch it here and hand Kotlin a RuntimeException, which
    // MergeVpnService turns into a clean shutdown instead of a crash.
    let spawned = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let engine = engine();
        start_monitor(engine);
        let token = CancellationToken::new();
        let mut current = engine.tunnel.lock();
        if let Some(old) = current.take() {
            old.cancel();
        }
        tunnel::spawn(
            engine.rt.handle(),
            owned,
            mtu.clamp(1280, 65535) as usize,
            engine.bal.clone(),
            token.clone(),
        )?;
        *current = Some(token);
        Ok::<(), std::io::Error>(())
    }));
    match spawned {
        Ok(Ok(())) => {}
        Ok(Err(err)) => {
            let _ = env.throw_new(
                "java/lang/RuntimeException",
                format!("netmerge start: {err}"),
            );
        }
        Err(payload) => {
            let msg = payload
                .downcast_ref::<String>()
                .map(|s| s.as_str())
                .or_else(|| payload.downcast_ref::<&'static str>().copied())
                .unwrap_or("unknown panic");
            let _ = env.throw_new(
                "java/lang/RuntimeException",
                format!("netmerge engine panicked: {msg}"),
            );
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_pause(_env: JNIEnv<'_>, _this: JObject<'_>) {
    if let Some(token) = engine().tunnel.lock().take() {
        token.cancel();
    }
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_stop(_env: JNIEnv<'_>, _this: JObject<'_>) {
    let engine = engine();
    if let Some(token) = engine.tunnel.lock().take() {
        token.cancel();
    }
    if let Some(token) = engine.monitor.lock().take() {
        token.cancel();
    }
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_startMonitor(_env: JNIEnv<'_>, _this: JObject<'_>) {
    start_monitor(engine());
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_isRunning(
    _env: JNIEnv<'_>,
    _this: JObject<'_>,
) -> jboolean {
    if engine().monitor.lock().is_some() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_setOwnerResolver(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    resolver: JObject<'_>,
) {
    owner::set_resolver(&mut env, Some(&resolver));
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_setNetworks(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    json: JString<'_>,
) {
    let Some(json) = java_string(&mut env, json) else {
        return;
    };
    if let Err(err) = apply_networks(engine(), &json) {
        tracing::warn!("setNetworks: {err}");
    }
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_setAutoWeights(
    _env: JNIEnv<'_>,
    _this: JObject<'_>,
    on: jboolean,
) {
    let engine = engine();
    engine.sched.set_auto(on != JNI_FALSE);
    reapply_networks(engine);
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_setIPv6Mode(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    mode: JString<'_>,
) {
    let Some(mode) = java_string(&mut env, mode) else {
        return;
    };
    if let Some(mode) = V6Mode::parse(&mode) {
        engine().bal.set_v6_mode(mode);
    } else {
        tracing::warn!("IPv6 mode must be auto, on or off");
    }
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_setLimitsJSON(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    json: JString<'_>,
) {
    let Some(json) = java_string(&mut env, json) else {
        return;
    };
    match serde_json::from_str::<std::collections::HashMap<String, f64>>(&json) {
        Ok(limits) => engine().sched.set_limits(limits),
        Err(err) => tracing::warn!("setLimitsJSON: {err}"),
    }
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_setLimit(
    mut env: JNIEnv<'_>,
    _this: JObject<'_>,
    name: JString<'_>,
    mbit: jdouble,
) {
    let Some(name) = java_string(&mut env, name) else {
        return;
    };
    engine().sched.set_limit(&name, mbit);
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_stats(env: JNIEnv<'_>, _this: JObject<'_>) -> jstring {
    let json = stats_json(engine());
    match env.new_string(json) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_autoSetEnabled(
    _env: JNIEnv<'_>,
    _this: JObject<'_>,
    enabled: jboolean,
    on: jboolean,
) {
    let engine = engine();
    engine
        .auto_pause
        .lock()
        .set_enabled(enabled != JNI_FALSE, on != JNI_FALSE);
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_autoStart(_env: JNIEnv<'_>, _this: JObject<'_>) {
    engine().auto_pause.lock().start(true);
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_autoUserSet(
    _env: JNIEnv<'_>,
    _this: JObject<'_>,
    on: jboolean,
) {
    let engine = engine();
    let (usable, _) = scheduler::usable_and_moving(&engine.sched.snapshot());
    engine.auto_pause.lock().user_set(on != JNI_FALSE, usable);
}

#[no_mangle]
pub extern "system" fn Java_netmerge_Native_autoTick(
    _env: JNIEnv<'_>,
    _this: JObject<'_>,
    on: jboolean,
) -> jlong {
    let engine = engine();
    let (usable, moving) = scheduler::usable_and_moving(&engine.sched.snapshot());
    let action = engine
        .auto_pause
        .lock()
        .tick(on != JNI_FALSE, usable, moving);
    action as jlong
}
