// Receives the GPU's pictures without a copy: the session host passes the AHardwareBuffers a Direct3D swap chain draws into
// over an abstract AF_UNIX SOCK_SEQPACKET socket, and Java wraps them as hardware bitmaps. A port of PocketNT's
// driver/gpu/ahb_jni.cpp for DeskBoxNT's package (GPLv3, see native/ntcore/UPSTREAM.md).
#include <android/hardware_buffer.h>
#include <android/hardware_buffer_jni.h>
#include <jni.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <cstring>

extern "C" {

// Connects to "<session>.ahb" and says which window's pictures are wanted: 0 for the desktop.
JNIEXPORT jint JNICALL Java_io_deskboxnt_desktop_DirectFrame_nativeConnect(JNIEnv* env, jclass, jstring jname, jlong view_hwnd) {
    if (!jname) return -1;
    const char* raw = env->GetStringUTFChars(jname, nullptr);
    if (!raw) return -1;
    const size_t length = std::strlen(raw);
    const int fd = ::socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (fd < 0) {
        env->ReleaseStringUTFChars(jname, raw);
        return -1;
    }
    sockaddr_un address{};
    address.sun_family = AF_UNIX;
    const size_t copied = std::min(length, sizeof(address.sun_path) - 2);
    std::memcpy(address.sun_path + 1, raw, copied);  // abstract: the first byte stays 0
    env->ReleaseStringUTFChars(jname, raw);
    const auto address_length = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + 1 + copied);
    if (::connect(fd, reinterpret_cast<sockaddr*>(&address), address_length) != 0) {
        ::close(fd);
        return -1;
    }
    const auto hwnd = static_cast<uint64_t>(view_hwnd);
    ssize_t sent;
    do sent = ::send(fd, &hwnd, sizeof hwnd, MSG_NOSIGNAL);
    while (sent < 0 && errno == EINTR);
    if (sent != static_cast<ssize_t>(sizeof hwnd)) {
        ::close(fd);
        return -1;
    }
    return fd;
}

JNIEXPORT jobject JNICALL Java_io_deskboxnt_desktop_DirectFrame_nativeReceive(JNIEnv* env, jclass, jint fd) {
    if (fd < 0) return nullptr;
    AHardwareBuffer* buffer = nullptr;
    if (AHardwareBuffer_recvHandleFromUnixSocket(fd, &buffer) != 0 || !buffer) return nullptr;
    jobject wrapped = AHardwareBuffer_toHardwareBuffer(env, buffer);
    AHardwareBuffer_release(buffer);  // the Java object holds its own reference
    return wrapped;
}

JNIEXPORT void JNICALL Java_io_deskboxnt_desktop_DirectFrame_nativeClose(JNIEnv*, jclass, jint fd) {
    if (fd >= 0) ::close(fd);
}

}  // extern "C"
