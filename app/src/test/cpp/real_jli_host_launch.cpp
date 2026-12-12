#include <jni.h>
#include <dlfcn.h>
#include <cstdio>
#include <cstdlib>

typedef jint (*JliLaunchFunction)(jint, char**, jint, const char**, jint,
        const char**, const char*, const char*, const char*, const char*, jboolean,
        jboolean, jboolean, jint);

/**
 * Tiny java-compatible launcher used by the host smoke test.
 * JLI may re-exec /proc/self/exe to perform its launcher setup, so every invocation
 * must accept the normal java argv layout and load JLI from the inherited env var.
 */
int main(int argc, char** argv) {
    const char* jliPath = std::getenv("NEXUS_TEST_JLI_PATH");
    if (argc < 1 || argv == nullptr || argv[0] == nullptr
            || jliPath == nullptr || jliPath[0] == '\0') {
        std::fprintf(stderr, "NEXUS_TEST_JLI_PATH or java argv is missing\n");
        return 2;
    }

    void* library = dlopen(jliPath, RTLD_NOW | RTLD_LOCAL);
    if (library == nullptr) {
        std::fprintf(stderr, "HOST_HELPER_DLOPEN_FAILED path=%s error=%s\n",
                jliPath, dlerror());
        return 3;
    }
    dlerror();
    JliLaunchFunction launch = reinterpret_cast<JliLaunchFunction>(dlsym(library, "JLI_Launch"));
    const char* symbolError = dlerror();
    if (launch == nullptr || symbolError != nullptr) {
        std::fprintf(stderr, "JLI_Launch is unavailable: %s\n",
                symbolError == nullptr ? "unknown" : symbolError);
        return 4;
    }

    const jint result = launch(static_cast<jint>(argc), argv, 0, nullptr, 0, nullptr,
            "", "", "java", "java", JNI_FALSE, JNI_FALSE, JNI_FALSE, 0);
    (void) library;  // JLI remains mapped if it returns or re-enters this launcher.
    std::fprintf(stderr, "HOST_JLI_RETURN=%d\n", static_cast<int>(result));
    return static_cast<int>(result);
}
