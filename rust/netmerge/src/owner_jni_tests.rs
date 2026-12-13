//! A minimal JNI table exercises the real owner bridge on an already-attached
//! worker. AttachGuard does not detach such threads or free their local refs.
use super::*;
use jni::sys::*;
use std::cell::{Cell, RefCell};
use std::ffi::{c_char, c_void};

thread_local! {
    static ENV: Cell<*mut jni::sys::JNIEnv> = const { Cell::new(std::ptr::null_mut()) };
    static JVM: Cell<*mut jni::sys::JavaVM> = const { Cell::new(std::ptr::null_mut()) };
    static STRINGS: Cell<usize> = const { Cell::new(0) };
    static FRAMES: RefCell<Vec<usize>> = const { RefCell::new(Vec::new()) };
    static PENDING: Cell<bool> = const { Cell::new(false) };
    static FAIL_ALLOCATION: Cell<bool> = const { Cell::new(false) };
}

unsafe extern "system" fn get_env(
    _: *mut jni::sys::JavaVM,
    out: *mut *mut c_void,
    _: jint,
) -> jint {
    *out = ENV.with(Cell::get).cast();
    JNI_OK
}
unsafe extern "system" fn get_vm(
    _: *mut jni::sys::JNIEnv,
    out: *mut *mut jni::sys::JavaVM,
) -> jint {
    *out = JVM.with(Cell::get);
    JNI_OK
}
unsafe extern "system" fn global(_: *mut jni::sys::JNIEnv, obj: jobject) -> jobject {
    obj
}
unsafe extern "system" fn delete_global(_: *mut jni::sys::JNIEnv, _: jobject) {}
unsafe extern "system" fn delete_local(_: *mut jni::sys::JNIEnv, obj: jobject) {
    if obj as usize >= 100 {
        STRINGS.with(|n| n.set(n.get() - 1));
    }
}
unsafe extern "system" fn new_string(_: *mut jni::sys::JNIEnv, _: *const c_char) -> jstring {
    if FAIL_ALLOCATION.with(Cell::get) {
        PENDING.with(|v| v.set(true));
        return std::ptr::null_mut();
    }
    STRINGS.with(|n| {
        n.set(n.get() + 1);
        (100 + n.get()) as jstring
    })
}
unsafe extern "system" fn exception(_: *mut jni::sys::JNIEnv) -> jthrowable {
    if PENDING.with(Cell::get) {
        2 as jthrowable
    } else {
        std::ptr::null_mut()
    }
}
unsafe extern "system" fn clear(_: *mut jni::sys::JNIEnv) {
    PENDING.with(|v| v.set(false));
}
unsafe extern "system" fn check(_: *mut jni::sys::JNIEnv) -> jboolean {
    if PENDING.with(Cell::get) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}
unsafe extern "system" fn class(_: *mut jni::sys::JNIEnv, _: jobject) -> jclass {
    3 as jclass
}
unsafe extern "system" fn method(
    _: *mut jni::sys::JNIEnv,
    _: jclass,
    _: *const c_char,
    _: *const c_char,
) -> jmethodID {
    4 as jmethodID
}
unsafe extern "system" fn call(
    _: *mut jni::sys::JNIEnv,
    _: jobject,
    _: jmethodID,
    _: *const jvalue,
) -> jlong {
    42
}
unsafe extern "system" fn push(_: *mut jni::sys::JNIEnv, _: jint) -> jint {
    FRAMES.with(|f| f.borrow_mut().push(STRINGS.with(Cell::get)));
    JNI_OK
}
unsafe extern "system" fn pop(_: *mut jni::sys::JNIEnv, _: jobject) -> jobject {
    let n = FRAMES.with(|f| f.borrow_mut().pop().unwrap());
    STRINGS.with(|s| s.set(n));
    std::ptr::null_mut()
}

#[test]
fn attached_worker_releases_local_strings_and_clears_allocation_exceptions() {
    // JNI tables contain optional function pointers and reserved pointers, all
    // valid when zeroed. Only the operations used by this bridge are installed.
    let mut native: JNINativeInterface_ = unsafe { std::mem::zeroed() };
    native.GetJavaVM = Some(get_vm);
    native.NewGlobalRef = Some(global);
    native.DeleteGlobalRef = Some(delete_global);
    native.DeleteLocalRef = Some(delete_local);
    native.NewStringUTF = Some(new_string);
    native.ExceptionOccurred = Some(exception);
    native.ExceptionClear = Some(clear);
    native.ExceptionCheck = Some(check);
    native.GetObjectClass = Some(class);
    native.GetMethodID = Some(method);
    native.CallLongMethodA = Some(call);
    native.PushLocalFrame = Some(push);
    native.PopLocalFrame = Some(pop);
    let env_ptr = Box::into_raw(Box::new(Box::leak(Box::new(native)) as *const _));
    let mut invoke: JNIInvokeInterface_ = unsafe { std::mem::zeroed() };
    invoke.GetEnv = Some(get_env);
    let vm_ptr = Box::into_raw(Box::new(Box::leak(Box::new(invoke)) as *const _));
    ENV.with(|e| e.set(env_ptr));
    JVM.with(|v| v.set(vm_ptr));
    let mut env = unsafe { jni::JNIEnv::from_raw(env_ptr).unwrap() };
    let resolver = unsafe { JObject::from_raw(1 as jobject) };
    set_resolver(&mut env, Some(&resolver));
    let local = "10.0.0.2:1234".parse().unwrap();
    let remote = "192.0.2.1:443".parse().unwrap();
    for _ in 0..100 {
        assert_eq!(owner_uid(6, local, remote), 42);
    }
    assert_eq!(
        STRINGS.with(Cell::get),
        0,
        "JNI local strings leaked on an attached worker"
    );
    FAIL_ALLOCATION.with(|v| v.set(true));
    assert_eq!(owner_uid(6, local, remote), -1);
    assert!(
        !PENDING.with(Cell::get),
        "allocation exceptions must not poison the worker"
    );
    set_resolver(&mut env, None);
}
