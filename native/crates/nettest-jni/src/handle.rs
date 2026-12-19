//! Conversion between Rust objects and opaque `long` handles held by Java.
//!
//! Java wrappers own each handle exclusively: they free it exactly once and never use
//! it afterwards. Mutable access is only requested for objects that Java confines to a
//! single thread (a Netty event loop).

use jni::sys::jlong;

use crate::error::{Error, Result};

/// Moves `value` to the heap and returns its address as a handle.
pub(crate) fn into_raw<T>(value: T) -> jlong {
    Box::into_raw(Box::new(value)) as jlong
}

/// Borrows the object behind `handle`.
///
/// # Safety
///
/// `handle` must be zero or come from [`into_raw::<T>`] and not have been freed.
pub(crate) unsafe fn as_ref<'a, T>(handle: jlong) -> Result<&'a T> {
    // SAFETY: guaranteed by the caller; null is rejected by `as_ref` on the pointer.
    unsafe { (handle as *const T).as_ref() }.ok_or(Error::NullHandle)
}

/// Mutably borrows the object behind `handle`.
///
/// # Safety
///
/// As for [`as_ref`], and no other reference to the object may exist.
pub(crate) unsafe fn as_mut<'a, T>(handle: jlong) -> Result<&'a mut T> {
    // SAFETY: guaranteed by the caller; null is rejected by `as_mut` on the pointer.
    unsafe { (handle as *mut T).as_mut() }.ok_or(Error::NullHandle)
}

/// Drops the object behind `handle`. Zero is ignored.
///
/// # Safety
///
/// `handle` must be zero or come from [`into_raw::<T>`] and not have been freed.
pub(crate) unsafe fn drop_raw<T>(handle: jlong) {
    if handle != 0 {
        // SAFETY: guaranteed by the caller.
        drop(unsafe { Box::from_raw(handle as *mut T) });
    }
}
