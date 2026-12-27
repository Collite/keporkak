package kp.cli

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import platform.osx.sockaddr_un
import platform.posix.AF_UNIX
import platform.posix.SOCK_STREAM
import platform.posix.close
import platform.posix.connect
import platform.posix.socket

// macOS (sockaddr_un is platform.osx's; the klib compiles on Linux too): sun_path is 104 bytes after a length and a family;
// a path must leave room for its NUL, as Python requires.
private const val SUN_PATH = 104

@OptIn(ExperimentalForeignApi::class)
internal actual fun connectUnix(path: String): Int = memScoped {
    val bytes = path.encodeToByteArray()
    if (bytes.size >= SUN_PATH) throw Unconnected("AF_UNIX path too long")
    val address = alloc<sockaddr_un>()
    address.sun_len = sizeOf<sockaddr_un>().convert()
    address.sun_family = AF_UNIX.convert()
    bytes.forEachIndexed { at, byte -> address.sun_path[at] = byte }
    address.sun_path[bytes.size] = 0
    val fd = socket(AF_UNIX, SOCK_STREAM, 0)
    if (fd < 0) throw Unconnected(reason())
    if (connect(fd, address.ptr.reinterpret(), sizeOf<sockaddr_un>().convert()) != 0) {
        val failed = reason()
        close(fd)
        throw Unconnected(failed)
    }
    fd
}
