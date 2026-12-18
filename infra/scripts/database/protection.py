"""Use the current Windows user's DPAPI key. No plaintext backup file is written."""

import ctypes
from ctypes import wintypes


class _Blob(ctypes.Structure):
    _fields_ = [("size", wintypes.DWORD), ("data", ctypes.POINTER(ctypes.c_ubyte))]


def protect(payload: bytes, *, decrypt: bool = False) -> bytes:
    if not payload or len(payload) > 0xFFFFFFFF:
        raise ValueError("Empty or oversized DPAPI input")
    buf = (ctypes.c_ubyte * len(payload)).from_buffer_copy(payload)
    src = _Blob(len(buf), buf)
    dst = _Blob()
    api = ctypes.windll.crypt32
    operation = api.CryptUnprotectData if decrypt else api.CryptProtectData
    # CRYPTPROTECT_UI_FORBIDDEN. Omitting CRYPTPROTECT_LOCAL_MACHINE binds it to this user.
    if not operation(ctypes.byref(src), None, None, None, None, 1, ctypes.byref(dst)):
        raise ValueError("DPAPI verification failed. Check Windows user, machine and file integrity.")
    try:
        return ctypes.string_at(dst.data, dst.size)
    finally:
        ctypes.windll.kernel32.LocalFree(ctypes.cast(dst.data, ctypes.c_void_p))
