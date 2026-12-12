#include <jni.h>
#include <dlfcn.h>
#include <cstdio>
#include <vector>

typedef jint (*JliLaunchFunction)(jint, char**, jint, const char**, jint,
        const char**, const char*, const char*, const char*, const char*, jboolean,
        jboolean, jboolean, jint);

int main(int argc, char** argv) {
    if (argc != 4 || argv[1] == nullptr || argv[2] == nullptr || argv[3] == nullptr) {
        std::fprintf(stderr, "usage: real_jli_host_launch libjli.so bin/java classes-dir\n");
        return 2;
    }
    std::fprintf(stderr, "HOST_HELPER_DLOPEN_PATH=%s\n", argv[1]);
    void* library = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (library == nullptr) {
        std::fprintf(stderr, "HOST_HELPER_DLOPEN_FAILED path=%s error=%s\n",
                argv[1], dlerror());
        return 3;
    }
    std::fprintf(stderr, "HOST_HELPER_DLOPEN_OK\n");
    dlerror();
    JliLaunchFunction launch = reinterpret_cast<JliLaunchFunction>(dlsym(library, "JLI_Launch"));
    const char* symbolError = dlerror();
    if (launch == nullptr || symbolError != nullptr) {
        std::fprintf(stderr, "JLI_Launch is unavailable: %s\n",
                symbolError == nullptr ? "unknown" : symbolError);
        return 4;
    }

    std::vector<char*> javaArgv;
    javaArgv.push_back(argv[2]);
    javaArgv.push_back(const_cast<char*>("-cp"));
    javaArgv.push_back(argv[3]);
    javaArgv.push_back(const_cast<char*>("NexusRealJvmSmoke"));
    javaArgv.push_back(nullptr);
    const jint result = launch(4, javaArgv.data(), 0, nullptr, 0, nullptr,
            "", "", "java", "java", JNI_FALSE, JNI_FALSE, JNI_FALSE, 0);
    (void) library;  // The JLI library stays loaded until this test process exits.
    std::fprintf(stderr, "HOST_JLI_RETURN=%d\n", static_cast<int>(result));
    return static_cast<int>(result);
}
