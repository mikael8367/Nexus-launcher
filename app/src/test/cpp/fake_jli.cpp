#include <jni.h>

extern "C" jint JLI_Launch(jint argc, char** argv, jint jargc, const char** jargv,
        jint appclassc, const char** appclassv, const char* fullversion,
        const char* dotversion, const char* pname, const char* lname, jboolean javaargs,
        jboolean cpwildcard, jboolean javaw, jint ergo) {
    (void) jargv;
    (void) appclassv;
    (void) fullversion;
    (void) dotversion;
    (void) javaargs;
    (void) cpwildcard;
    (void) javaw;
    (void) ergo;
    if (argc == 4 && jargc == 0 && appclassc == 0 && argv != nullptr
            && argv[0] != nullptr && argv[1] != nullptr && argv[2] != nullptr && argv[3] != nullptr
            && argv[4] == nullptr
            && __builtin_strcmp(argv[0], "java.fake") == 0
            && __builtin_strcmp(argv[1], "-Xmx512m") == 0
            && __builtin_strcmp(argv[2], "\xe2\x9c\x93") == 0
            && __builtin_strcmp(argv[3], "sample.Main") == 0
            && __builtin_strcmp(pname, "java") == 0
            && __builtin_strcmp(lname, "java") == 0) return 73;
    return 74;
}
