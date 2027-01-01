#include <jni.h>
#include <wimlib.h>

#include <fcntl.h>
#include <unistd.h>

#include <cerrno>
#include <chrono>
#include <cstdint>
#include <mutex>
#include <sstream>
#include <string>

namespace {

std::string json_escape(const char* value) {
    if (value == nullptr) return "";
    std::ostringstream output;
    for (const unsigned char ch : std::string(value)) {
        switch (ch) {
            case '\\': output << "\\\\"; break;
            case '"': output << "\\\""; break;
            case '\b': output << "\\b"; break;
            case '\f': output << "\\f"; break;
            case '\n': output << "\\n"; break;
            case '\r': output << "\\r"; break;
            case '\t': output << "\\t"; break;
            default:
                if (ch < 0x20) {
                    constexpr char hex[] = "0123456789abcdef";
                    output << "\\u00" << hex[ch >> 4] << hex[ch & 0x0f];
                } else {
                    output << static_cast<char>(ch);
                }
        }
    }
    return output.str();
}

class UtfChars {
public:
    UtfChars(JNIEnv* env, jstring value) : env_(env), value_(value) {
        chars_ = value == nullptr ? nullptr : env_->GetStringUTFChars(value, nullptr);
    }
    ~UtfChars() {
        if (chars_ != nullptr) env_->ReleaseStringUTFChars(value_, chars_);
    }
    const char* get() const { return chars_; }
    bool valid() const { return chars_ != nullptr; }

private:
    JNIEnv* env_;
    jstring value_;
    const char* chars_ = nullptr;
};

class ProgressContext {
public:
    ProgressContext(JNIEnv* env, jobject callback) {
        if (callback == nullptr || env->GetJavaVM(&vm_) != JNI_OK) return;
        jclass cls = env->GetObjectClass(callback);
        if (cls == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return;
        }
        method_ = env->GetMethodID(cls, "onProgress", "(IJJ)Z");
        env->DeleteLocalRef(cls);
        if (method_ == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return;
        }
        callback_ = env->NewGlobalRef(callback);
        if (callback_ == nullptr && env->ExceptionCheck()) env->ExceptionClear();
    }

    ~ProgressContext() {
        if (callback_ == nullptr || vm_ == nullptr) return;
        bool attached = false;
        JNIEnv* env = environment(attached);
        if (env != nullptr) env->DeleteGlobalRef(callback_);
        if (attached) vm_->DetachCurrentThread();
    }

    bool valid() const { return vm_ != nullptr && callback_ != nullptr && method_ != nullptr; }

    enum wimlib_progress_status report(int kind, uint64_t completed, uint64_t total) {
        std::lock_guard<std::mutex> guard(report_mutex_);
        const auto now = std::chrono::steady_clock::now();
        if (completed != total && last_report_.time_since_epoch().count() != 0 &&
            now - last_report_ < std::chrono::milliseconds(100)) {
            return WIMLIB_PROGRESS_STATUS_CONTINUE;
        }
        last_report_ = now;

        bool attached = false;
        JNIEnv* env = environment(attached);
        if (env == nullptr || !valid()) {
            if (attached) vm_->DetachCurrentThread();
            return WIMLIB_PROGRESS_STATUS_ABORT;
        }
        const jboolean keep_going = env->CallBooleanMethod(
            callback_, method_, static_cast<jint>(kind),
            static_cast<jlong>(completed), static_cast<jlong>(total));
        const bool exception = env->ExceptionCheck();
        if (exception) env->ExceptionClear();
        if (attached) vm_->DetachCurrentThread();
        return (!exception && keep_going == JNI_TRUE)
            ? WIMLIB_PROGRESS_STATUS_CONTINUE
            : WIMLIB_PROGRESS_STATUS_ABORT;
    }

private:
    JNIEnv* environment(bool& attached) {
        attached = false;
        if (vm_ == nullptr) return nullptr;
        JNIEnv* env = nullptr;
        const jint status = vm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (status == JNI_OK) return env;
        if (status != JNI_EDETACHED) return nullptr;
        if (vm_->AttachCurrentThread(&env, nullptr) != JNI_OK) return nullptr;
        attached = true;
        return env;
    }

    JavaVM* vm_ = nullptr;
    jobject callback_ = nullptr;
    jmethodID method_ = nullptr;
    std::mutex report_mutex_;
    std::chrono::steady_clock::time_point last_report_{};
};

enum wimlib_progress_status progress_callback(
    enum wimlib_progress_msg message,
    union wimlib_progress_info* info,
    void* opaque) {
    auto* context = static_cast<ProgressContext*>(opaque);
    if (context == nullptr || info == nullptr || !context->valid()) {
        return WIMLIB_PROGRESS_STATUS_ABORT;
    }
    switch (message) {
        case WIMLIB_PROGRESS_MSG_EXTRACT_FILE_STRUCTURE:
            return context->report(1, info->extract.current_file_count, info->extract.end_file_count);
        case WIMLIB_PROGRESS_MSG_EXTRACT_STREAMS:
            return context->report(2, info->extract.completed_bytes, info->extract.total_bytes);
        case WIMLIB_PROGRESS_MSG_EXTRACT_METADATA:
            return context->report(3, info->extract.current_file_count, info->extract.end_file_count);
        case WIMLIB_PROGRESS_MSG_VERIFY_INTEGRITY:
            return context->report(4, info->integrity.completed_bytes, info->integrity.total_bytes);
        case WIMLIB_PROGRESS_MSG_VERIFY_STREAMS:
            return context->report(4, info->verify_streams.completed_bytes, info->verify_streams.total_bytes);
        default:
            return WIMLIB_PROGRESS_STATUS_CONTINUE;
    }
}

std::string error_json(int error) {
    const char* message = wimlib_get_error_string(static_cast<enum wimlib_error_code>(error));
    std::ostringstream json;
    json << "{\"error\":" << error << ",\"message\":\""
         << json_escape(message) << "\",\"images\":[]}";
    return json.str();
}

const char* property(WIMStruct* wim, int image, const char* name) {
    const char* result = wimlib_get_image_property(wim, image, name);
    return result == nullptr ? "" : result;
}

int open_wim(
    const char* path,
    WIMStruct** result,
    int flags,
    ProgressContext* progress = nullptr) {
    if (progress == nullptr) {
        return wimlib_open_wim(path, flags, result);
    }
    return wimlib_open_wim_with_progress(path, flags, result, progress_callback, progress);
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM*, void*) {
    if (wimlib_global_init(0) != 0) return JNI_ERR;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL JNI_OnUnload(JavaVM*, void*) {
    wimlib_global_cleanup();
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_deskboxnt_provisioning_nativebridge_JniWimEngine_nativeVersion(
    JNIEnv* env, jobject) {
    return env->NewStringUTF(wimlib_get_version_string());
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_deskboxnt_provisioning_nativebridge_JniWimEngine_nativeInspect(
    JNIEnv* env, jobject, jstring path_value) {
    if (path_value == nullptr) {
        return env->NewStringUTF(error_json(WIMLIB_ERR_INVALID_PARAM).c_str());
    }
    UtfChars path(env, path_value);
    if (!path.valid()) return nullptr;

    WIMStruct* wim = nullptr;
    const int error = open_wim(path.get(), &wim, 0);
    if (error != 0) return env->NewStringUTF(error_json(error).c_str());

    struct wimlib_wim_info info{};
    wimlib_get_wim_info(wim, &info);
    std::ostringstream json;
    json << "{\"error\":0,\"images\":[";
    for (uint32_t index = 1; index <= info.image_count; ++index) {
        if (index != 1) json << ',';
        json << "{\"index\":" << index
             << ",\"name\":\"" << json_escape(wimlib_get_image_name(wim, index)) << '"'
             << ",\"description\":\"" << json_escape(wimlib_get_image_description(wim, index)) << '"'
             << ",\"editionId\":\"" << json_escape(property(wim, index, "WINDOWS/EDITIONID")) << '"'
             << ",\"architecture\":\"" << json_escape(property(wim, index, "WINDOWS/ARCH")) << '"'
             << ",\"language\":\"" << json_escape(property(wim, index, "WINDOWS/LANGUAGES/DEFAULT")) << '"'
             << ",\"build\":\"" << json_escape(property(wim, index, "WINDOWS/VERSION/BUILD")) << '"'
             << ",\"serviceBuild\":\"" << json_escape(property(wim, index, "WINDOWS/VERSION/SPBUILD")) << '"'
             << ",\"totalBytes\":\"" << json_escape(property(wim, index, "TOTALBYTES")) << "\"}";
    }
    json << "]}";
    wimlib_free(wim);
    return env->NewStringUTF(json.str().c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_io_deskboxnt_provisioning_nativebridge_JniWimEngine_nativeVerify(
    JNIEnv* env, jobject, jstring path_value, jobject callback) {
    UtfChars path(env, path_value);
    if (!path.valid()) return path_value == nullptr ? WIMLIB_ERR_INVALID_PARAM : WIMLIB_ERR_NOMEM;
    if (callback == nullptr) return WIMLIB_ERR_INVALID_PARAM;
    ProgressContext progress(env, callback);
    if (!progress.valid()) return WIMLIB_ERR_INVALID_PARAM;
    WIMStruct* wim = nullptr;
    int error = open_wim(path.get(), &wim, 0, &progress);
    if (error == 0) error = wimlib_verify_wim(wim, 0);
    if (wim != nullptr) wimlib_free(wim);
    return error;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_deskboxnt_provisioning_nativebridge_JniWimEngine_nativeExtract(
    JNIEnv* env, jobject, jstring path_value, jint image_index,
    jstring target_value, jobject callback) {
    UtfChars path(env, path_value);
    UtfChars target(env, target_value);
    if (!path.valid() || !target.valid()) {
        return path_value == nullptr || target_value == nullptr
            ? WIMLIB_ERR_INVALID_PARAM
            : WIMLIB_ERR_NOMEM;
    }
    if (callback == nullptr) return WIMLIB_ERR_INVALID_PARAM;

    ProgressContext progress(env, callback);
    if (!progress.valid()) return WIMLIB_ERR_INVALID_PARAM;
    WIMStruct* wim = nullptr;
    int error = open_wim(
        path.get(), &wim, WIMLIB_OPEN_FLAG_CHECK_INTEGRITY, &progress);
    if (error == 0) {
        error = wimlib_extract_image(
            wim, image_index, target.get(),
            // Junction targets stay relative to the image; the session root preparation removes them as host links.
            WIMLIB_EXTRACT_FLAG_NO_ACLS | WIMLIB_EXTRACT_FLAG_NORPFIX);
    }
    if (wim != nullptr) wimlib_free(wim);
    return error;
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_deskboxnt_provisioning_nativebridge_JniWimEngine_nativeErrorString(
    JNIEnv* env, jobject, jint code) {
    return env->NewStringUTF(
        wimlib_get_error_string(static_cast<enum wimlib_error_code>(code)));
}

extern "C" JNIEXPORT jint JNICALL
Java_io_deskboxnt_provisioning_nativebridge_JniWimEngine_nativeSyncFs(
    JNIEnv* env, jobject, jstring path_value) {
    if (path_value == nullptr) return EINVAL;
    UtfChars path(env, path_value);
    if (!path.valid()) return ENOMEM;
    const int fd = open(path.get(), O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (fd < 0) return errno;
    const int result = syncfs(fd) == 0 ? 0 : errno;
    close(fd);
    return result;
}
