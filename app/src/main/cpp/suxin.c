#include <jni.h>
#include <dlfcn.h>
#include "ort/onnxruntime_c_api.h"

// 通过稳定 C API 表复用 sherpa 的 ORT，不链接第二份带版本符号的运行库。
typedef struct {
    void *lib;
    const OrtApi *api;
    OrtEnv *env;
    OrtSession *session;
    OrtMemoryInfo *memory;
} Driver;

static void fail(JNIEnv *jni, const char *message) {
    if (!(*jni)->ExceptionCheck(jni)) {
        jclass type = (*jni)->FindClass(jni, "java/lang/IllegalStateException");
        if (type) (*jni)->ThrowNew(jni, type, message);
    }
}

#define CHECK(call) do { \
    OrtStatus *status = api->call; \
    if (status) { \
        fail(jni, api->GetErrorMessage(status)); \
        api->ReleaseStatus(status); \
        goto cleanup; \
    } \
} while (0)

static void destroy(Driver *d) {
    if (!d) return;
    if (d->session) d->api->ReleaseSession(d->session);
    if (d->memory) d->api->ReleaseMemoryInfo(d->memory);
    if (d->env) d->api->ReleaseEnv(d->env);
    if (d->lib) dlclose(d->lib);
    free(d);
}

JNIEXPORT jlong JNICALL Java_com_yousheng_live_engine_tts_SuxinNative_open(
        JNIEnv *jni, jobject self, jstring path, jint threads) {
    Driver *d = calloc(1, sizeof(*d));
    if (!d) { fail(jni, "ORT allocation failed"); return 0; }
    d->lib = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
    const OrtApiBase *(*base)(void) = d->lib ? dlsym(d->lib, "OrtGetApiBase") : NULL;
    const OrtApi *api = d->api = base ? base()->GetApi(ORT_API_VERSION) : NULL;
    if (!api) { fail(jni, "ORT API 20 unavailable"); destroy(d); return 0; }
    OrtSessionOptions *opts = NULL;
    const char *model = (*jni)->GetStringUTFChars(jni, path, NULL);
    if (!model) goto cleanup;
    CHECK(CreateEnv(ORT_LOGGING_LEVEL_WARNING, "Suxin", &d->env));
    CHECK(CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &d->memory));
    CHECK(CreateSessionOptions(&opts));
    CHECK(SetIntraOpNumThreads(opts, threads));
    CHECK(AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0"));
    CHECK(CreateSession(d->env, model, opts, &d->session));
cleanup:
    if (model) (*jni)->ReleaseStringUTFChars(jni, path, model);
    if (opts) api->ReleaseSessionOptions(opts);
    if ((*jni)->ExceptionCheck(jni)) { destroy(d); return 0; }
    return (jlong)(intptr_t)d;
}

JNIEXPORT void JNICALL Java_com_yousheng_live_engine_tts_SuxinNative_close(
        JNIEnv *jni, jobject self, jlong handle) {
    destroy((Driver *)(intptr_t)handle);
}

JNIEXPORT jfloatArray JNICALL Java_com_yousheng_live_engine_tts_SuxinNative_run(
        JNIEnv *jni, jobject self, jlong handle, jlongArray ids, jfloat speed) {
    Driver *d = (Driver *)(intptr_t)handle;
    const OrtApi *api = d->api;
    const char *names[] = {"input", "input_lengths", "scales"};
    const char *output = "output";
    OrtValue *inputs[3] = {0}, *wave = NULL;
    OrtTensorTypeAndShapeInfo *info = NULL;
    ONNXTensorElementDataType type;
    jfloatArray result = NULL;
    int64_t n = (*jni)->GetArrayLength(jni, ids);
    int64_t shape[] = {1, n}, three = 3;
    jlong tokens[258];
    if (n < 3 || n > 258) { fail(jni, "Invalid phoneme count"); return NULL; }
    (*jni)->GetLongArrayRegion(jni, ids, 0, n, tokens);
    if ((*jni)->ExceptionCheck(jni)) return NULL;
    float scales[] = {0, 1.f / speed, 0};
    CHECK(CreateTensorWithDataAsOrtValue(d->memory, tokens, n * sizeof(jlong), shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &inputs[0]));
    CHECK(CreateTensorWithDataAsOrtValue(d->memory, &n, sizeof(n), shape, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &inputs[1]));
    CHECK(CreateTensorWithDataAsOrtValue(d->memory, scales, sizeof(scales), &three, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inputs[2]));
    CHECK(Run(d->session, NULL, names, (const OrtValue *const *)inputs, 3, &output, 1, &wave));
    CHECK(GetTensorTypeAndShape(wave, &info));
    CHECK(GetTensorElementType(info, &type));
    size_t count = 0;
    CHECK(GetTensorShapeElementCount(info, &count));
    if (type != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT || !count || count > 22050 * 90) {
        fail(jni, "Invalid Suxin waveform"); goto cleanup;
    }
    void *data = NULL;
    CHECK(GetTensorMutableData(wave, &data));
    result = (*jni)->NewFloatArray(jni, count);
    if (result) (*jni)->SetFloatArrayRegion(jni, result, 0, count, data);
cleanup:
    if (info) api->ReleaseTensorTypeAndShapeInfo(info);
    if (wave) api->ReleaseValue(wave);
    for (int i = 0; i < 3; ++i) if (inputs[i]) api->ReleaseValue(inputs[i]);
    return result;
}
