#include <jni.h>
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "ort/onnxruntime_c_api.h"

// MOSS-TTS-Nano 的多图 ONNX 推理：一个 OrtEnv 共享给 prefill / decode_step / local_fixed_sampled_frame / 声码器 decode_full。
// 上一轮输出留在原生侧，下一步按索引直通（KV cache 零拷贝），只有小张量经过 JNI；复用 sherpa 带的 ORT，不链接第二份运行库。
#define MAX_GRAPHS 8
#define MAX_NAME 40
#define MAX_TENSORS 64
#define MAX_RANK 8
#define TYPE_FLOAT 1
#define TYPE_INT32 6

typedef struct {
    char name[MAX_NAME];
    OrtSession *session;
    OrtValue **outs;
    int nOuts;
} Graph;

typedef struct {
    void *lib;
    const OrtApi *api;
    OrtEnv *env;
    OrtMemoryInfo *memory;
    int threads;
    Graph graphs[MAX_GRAPHS];
    int nGraphs;
} Env;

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

static void releaseOuts(const OrtApi *api, Graph *g) {
    if (g->outs) {
        for (int i = 0; i < g->nOuts; ++i) if (g->outs[i]) api->ReleaseValue(g->outs[i]);
        free(g->outs);
    }
    g->outs = NULL;
    g->nOuts = 0;
}

static Graph *findGraph(Env *e, const char *name) {
    for (int i = 0; i < e->nGraphs; ++i) if (!strcmp(e->graphs[i].name, name)) return &e->graphs[i];
    return NULL;
}

static void destroy(Env *e) {
    if (!e) return;
    if (e->api) {
        for (int i = 0; i < e->nGraphs; ++i) {
            releaseOuts(e->api, &e->graphs[i]);
            if (e->graphs[i].session) e->api->ReleaseSession(e->graphs[i].session);
        }
        if (e->memory) e->api->ReleaseMemoryInfo(e->memory);
        if (e->env) e->api->ReleaseEnv(e->env);
    }
    if (e->lib) dlclose(e->lib);
    free(e);
}

JNIEXPORT jlong JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_create(
        JNIEnv *jni, jobject self, jint threads) {
    Env *e = calloc(1, sizeof(*e));
    if (!e) { fail(jni, "ORT allocation failed"); return 0; }
    const OrtApiBase *(*base)(void) = NULL;
    e->threads = threads < 1 ? 1 : (threads > 8 ? 8 : threads);
    e->lib = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
    base = e->lib ? dlsym(e->lib, "OrtGetApiBase") : NULL;
    e->api = base ? base()->GetApi(ORT_API_VERSION) : NULL;
    if (!e->api) { fail(jni, "ORT API 20 unavailable"); destroy(e); return 0; }
    const OrtApi *api = e->api;
    CHECK(CreateEnv(ORT_LOGGING_LEVEL_WARNING, "Moss", &e->env));
    CHECK(CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &e->memory));
    return (jlong)(intptr_t)e;
cleanup:
    destroy(e);
    return 0;
}

JNIEXPORT void JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_load(
        JNIEnv *jni, jobject self, jlong handle, jstring jname, jstring jpath) {
    Env *e = (Env *)(intptr_t)handle;
    const OrtApi *api = e->api;
    Graph *g = NULL;
    OrtSessionOptions *opts = NULL;
    int fresh = 0;
    const char *name = (*jni)->GetStringUTFChars(jni, jname, NULL);
    const char *path = name ? (*jni)->GetStringUTFChars(jni, jpath, NULL) : NULL;
    if (!name || !path) goto cleanup;
    if (strlen(name) >= MAX_NAME) { fail(jni, "graph name too long"); goto cleanup; }
    g = findGraph(e, name);
    if (g) {
        releaseOuts(api, g);
        if (g->session) { api->ReleaseSession(g->session); g->session = NULL; }
    } else {
        if (e->nGraphs >= MAX_GRAPHS) { fail(jni, "too many graphs"); goto cleanup; }
        g = &e->graphs[e->nGraphs++];
        fresh = 1;
    }
    CHECK(CreateSessionOptions(&opts));
    CHECK(SetIntraOpNumThreads(opts, e->threads));
    CHECK(AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0"));
    CHECK(CreateSession(e->env, path, opts, &g->session));
    snprintf(g->name, MAX_NAME, "%s", name);
cleanup:
    if (fresh && !g->session) e->nGraphs--;
    if (name) (*jni)->ReleaseStringUTFChars(jni, jname, name);
    if (path) (*jni)->ReleaseStringUTFChars(jni, jpath, path);
    if (opts) api->ReleaseSessionOptions(opts);
}

JNIEXPORT void JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_releaseGraph(
        JNIEnv *jni, jobject self, jlong handle, jstring jname) {
    Env *e = (Env *)(intptr_t)handle;
    const char *name = (*jni)->GetStringUTFChars(jni, jname, NULL);
    if (!name) return;
    Graph *g = findGraph(e, name);
    if (g) {
        releaseOuts(e->api, g);
        if (g->session) { e->api->ReleaseSession(g->session); g->session = NULL; }
        g->name[0] = 0;
    }
    (*jni)->ReleaseStringUTFChars(jni, jname, name);
}

/**
 * 运行一张图。passThrough[i] >= 0 表示第 i 个输入直接用本图上一轮第 passThrough[i] 个输出（零拷贝），
 * 此时 inData[i] 忽略；否则按 inTypes[i]（1=float，6=int32）用 inData[i] + inShapes[i] 造张量。
 * 输出留在原生侧，用 outInts / outFloats / lastStep 读取；旧输出在本轮 Run 完成后才释放（它们可能正是本轮输入）。
 */
JNIEXPORT void JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_run(
        JNIEnv *jni, jobject self, jlong handle, jstring jname,
        jobjectArray inNames, jintArray inTypes, jobjectArray inShapes, jobjectArray inData,
        jintArray passThrough, jobjectArray outNames) {
    Env *e = (Env *)(intptr_t)handle;
    const OrtApi *api = e->api;
    Graph *g = NULL;
    const char *inPtrs[MAX_TENSORS] = {0}, *outPtrs[MAX_TENSORS] = {0};
    jstring inObjs[MAX_TENSORS] = {0}, outObjs[MAX_TENSORS] = {0};
    OrtValue *inputs[MAX_TENSORS] = {0}, *made[MAX_TENSORS] = {0};
    jobject dataArr[MAX_TENSORS] = {0};
    void *pinned[MAX_TENSORS] = {0};
    jint pinnedType[MAX_TENSORS] = {0};
    jint *types = NULL, *pt = NULL;
    OrtValue **outs = NULL;
    jsize n = 0, nOut = 0;
    const char *name = (*jni)->GetStringUTFChars(jni, jname, NULL);
    if (!name) return;
    g = findGraph(e, name);
    if (!g || !g->session) { fail(jni, "graph not loaded"); goto cleanup; }
    n = (*jni)->GetArrayLength(jni, inNames);
    nOut = (*jni)->GetArrayLength(jni, outNames);
    if (n > MAX_TENSORS || nOut > MAX_TENSORS || (*jni)->GetArrayLength(jni, outNames) != nOut ||
        (*jni)->GetArrayLength(jni, inTypes) != n || (*jni)->GetArrayLength(jni, inShapes) != n ||
        (*jni)->GetArrayLength(jni, inData) != n || (*jni)->GetArrayLength(jni, passThrough) != n) {
        fail(jni, "tensor array length mismatch"); goto cleanup;
    }
    types = (*jni)->GetIntArrayElements(jni, inTypes, NULL);
    pt = (*jni)->GetIntArrayElements(jni, passThrough, NULL);
    if ((*jni)->ExceptionCheck(jni)) goto cleanup;
    for (int i = 0; i < n; ++i) {
        inObjs[i] = (jstring)(*jni)->GetObjectArrayElement(jni, inNames, i);
        inPtrs[i] = inObjs[i] ? (*jni)->GetStringUTFChars(jni, inObjs[i], NULL) : NULL;
    }
    for (int i = 0; i < nOut; ++i) {
        outObjs[i] = (jstring)(*jni)->GetObjectArrayElement(jni, outNames, i);
        outPtrs[i] = outObjs[i] ? (*jni)->GetStringUTFChars(jni, outObjs[i], NULL) : NULL;
    }
    if ((*jni)->ExceptionCheck(jni)) goto cleanup;
    outs = calloc(nOut, sizeof(OrtValue *));
    if (!outs) { fail(jni, "allocation failed"); goto cleanup; }
    for (int i = 0; i < n; ++i) {
        if (pt[i] >= 0) {
            if (!g->outs || pt[i] >= g->nOuts || !g->outs[pt[i]]) { fail(jni, "pass-through output expired"); goto cleanup; }
            inputs[i] = g->outs[pt[i]];
            continue;
        }
        jintArray shape = (jintArray)(*jni)->GetObjectArrayElement(jni, inShapes, i);
        jsize rank = shape ? (*jni)->GetArrayLength(jni, shape) : 0;
        // GetIntArrayRegion 按 32 位写入，先落到 jint 缓冲再扩展成 ORT 要的 int64 维度，否则秩 ≥ 2 的形状会被拼成一个超大数
        jint jdims[MAX_RANK] = {0};
        int64_t dims[MAX_RANK] = {1, 1, 1, 1, 1, 1, 1, 1};
        size_t count = 1;
        if (rank < 1 || rank > MAX_RANK) { fail(jni, "invalid tensor rank"); goto cleanup; }
        (*jni)->GetIntArrayRegion(jni, shape, 0, rank, jdims);
        if ((*jni)->ExceptionCheck(jni)) goto cleanup;
        for (int r = 0; r < rank; ++r) dims[r] = (int64_t)jdims[r];
        for (int r = 0; r < rank; ++r) {
            if (dims[r] < 0 || dims[r] > 100000000 || count > (size_t)-1 / (size_t)(dims[r] ? dims[r] : 1)) { fail(jni, "invalid tensor shape"); goto cleanup; }
            count *= (size_t)dims[r];
        }
        dataArr[i] = (*jni)->GetObjectArrayElement(jni, inData, i);
        if (types[i] == TYPE_INT32) {
            pinnedType[i] = TYPE_INT32;
            jint *p = dataArr[i] ? (*jni)->GetIntArrayElements(jni, (jintArray)dataArr[i], NULL) : NULL;
            pinned[i] = p;
            if (!p || (*jni)->GetArrayLength(jni, (jintArray)dataArr[i]) != (jsize)count) { fail(jni, "int32 input size mismatch"); goto cleanup; }
            CHECK(CreateTensorWithDataAsOrtValue(e->memory, p, count * 4, dims, rank, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32, &made[i]));
        } else if (types[i] == TYPE_FLOAT) {
            pinnedType[i] = TYPE_FLOAT;
            jfloat *p = dataArr[i] ? (*jni)->GetFloatArrayElements(jni, (jfloatArray)dataArr[i], NULL) : NULL;
            pinned[i] = p;
            if (!p || (*jni)->GetArrayLength(jni, (jfloatArray)dataArr[i]) != (jsize)count) { fail(jni, "float input size mismatch"); goto cleanup; }
            CHECK(CreateTensorWithDataAsOrtValue(e->memory, p, count * 4, dims, rank, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &made[i]));
        } else {
            fail(jni, "unsupported input tensor type"); goto cleanup;
        }
        inputs[i] = made[i];
    }
    CHECK(Run(g->session, NULL, inPtrs, (const OrtValue *const *)inputs, n, outPtrs, nOut, outs));
    for (int i = 0; i < nOut; ++i) if (!outs[i]) { fail(jni, "missing output tensor"); goto cleanup; }
    releaseOuts(api, g);
    g->outs = outs;
    g->nOuts = nOut;
    outs = NULL;
cleanup:
    if (outs) {
        for (int i = 0; i < nOut; ++i) if (outs[i]) api->ReleaseValue(outs[i]);
        free(outs);
    }
    for (int i = 0; i < n; ++i) {
        if (pinned[i]) {
            if (pinnedType[i] == TYPE_INT32) (*jni)->ReleaseIntArrayElements(jni, (jintArray)dataArr[i], (jint *)pinned[i], JNI_ABORT);
            else (*jni)->ReleaseFloatArrayElements(jni, (jfloatArray)dataArr[i], (jfloat *)pinned[i], JNI_ABORT);
        }
        if (made[i]) api->ReleaseValue(made[i]);
    }
    if (types) (*jni)->ReleaseIntArrayElements(jni, inTypes, types, JNI_ABORT);
    if (pt) (*jni)->ReleaseIntArrayElements(jni, passThrough, pt, JNI_ABORT);
    for (int i = 0; i < n; ++i) if (inPtrs[i]) (*jni)->ReleaseStringUTFChars(jni, inObjs[i], inPtrs[i]);
    for (int i = 0; i < nOut; ++i) if (outPtrs[i]) (*jni)->ReleaseStringUTFChars(jni, outObjs[i], outPtrs[i]);
    (*jni)->ReleaseStringUTFChars(jni, jname, name);
}

/** 把 from 图上一轮的输出整组转移给 to 图（prefill 的 present → decode_step 的 past），from 不再持有 */
JNIEXPORT void JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_adopt(
        JNIEnv *jni, jobject self, jlong handle, jstring jto, jstring jfrom) {
    Env *e = (Env *)(intptr_t)handle;
    const char *to = (*jni)->GetStringUTFChars(jni, jto, NULL);
    const char *from = to ? (*jni)->GetStringUTFChars(jni, jfrom, NULL) : NULL;
    if (!to || !from) { if (to) (*jni)->ReleaseStringUTFChars(jni, jto, to); return; }
    Graph *dst = findGraph(e, to), *src = findGraph(e, from);
    if (!dst || !src || !src->outs) { fail(jni, "adopt: graph or outputs missing"); goto done; }
    releaseOuts(e->api, dst);
    dst->outs = src->outs;
    dst->nOuts = src->nOuts;
    src->outs = NULL;
    src->nOuts = 0;
done:
    (*jni)->ReleaseStringUTFChars(jni, jto, to);
    (*jni)->ReleaseStringUTFChars(jni, jfrom, from);
}

static Graph *graphOf(JNIEnv *jni, Env *e, jstring jname, jint idx, OrtTensorTypeAndShapeInfo **info) {
    const OrtApi *api = e->api;
    Graph *g = NULL;
    const char *name = (*jni)->GetStringUTFChars(jni, jname, NULL);
    if (!name) return NULL;
    g = findGraph(e, name);
    (*jni)->ReleaseStringUTFChars(jni, jname, name);
    if (!g || !g->outs || idx < 0 || idx >= g->nOuts || !g->outs[idx]) { fail(jni, "output tensor not available"); return NULL; }
    if (api->GetTensorTypeAndShape(g->outs[idx], info) != NULL) { fail(jni, "GetTensorTypeAndShape failed"); return NULL; }
    return g;
}

JNIEXPORT jintArray JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_outShape(
        JNIEnv *jni, jobject self, jlong handle, jstring jname, jint idx) {
    Env *e = (Env *)(intptr_t)handle;
    OrtTensorTypeAndShapeInfo *info = NULL;
    Graph *g = graphOf(jni, e, jname, idx, &info);
    jintArray result = NULL;
    if (!g) return NULL;
    size_t rank = 0;
    int64_t dims[MAX_RANK] = {0};
    if (e->api->GetDimensionsCount(info, &rank) != NULL || rank > MAX_RANK) { fail(jni, "GetDimensionsCount failed"); goto done; }
    if (e->api->GetDimensions(info, dims, rank) != NULL) { fail(jni, "GetDimensions failed"); goto done; }
    result = (*jni)->NewIntArray(jni, (jsize)rank);
    if (result) {
        jint tmp[MAX_RANK];
        for (size_t i = 0; i < rank; ++i) tmp[i] = (jint)dims[i];
        (*jni)->SetIntArrayRegion(jni, result, 0, (jsize)rank, tmp);
    }
done:
    if (info) e->api->ReleaseTensorTypeAndShapeInfo(info);
    return result;
}

JNIEXPORT jint JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_outType(
        JNIEnv *jni, jobject self, jlong handle, jstring jname, jint idx) {
    Env *e = (Env *)(intptr_t)handle;
    OrtTensorTypeAndShapeInfo *info = NULL;
    Graph *g = graphOf(jni, e, jname, idx, &info);
    ONNXTensorElementDataType type = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
    if (!g) return (jint)type;
    if (e->api->GetTensorElementType(info, &type) != NULL) fail(jni, "GetTensorElementType failed");
    if (info) e->api->ReleaseTensorTypeAndShapeInfo(info);
    return (jint)type;
}

static void *mutableData(JNIEnv *jni, Env *e, OrtValue *v, size_t *count) {
    OrtTensorTypeAndShapeInfo *info = NULL;
    void *data = NULL;
    const OrtApi *api = e->api;
    if (api->GetTensorTypeAndShape(v, &info) != NULL || api->GetTensorShapeElementCount(info, count) != NULL || !*count || *count > 400000000u) {
        fail(jni, "tensor size invalid");
    } else if (api->GetTensorMutableData(v, &data) != NULL || !data) {
        fail(jni, "GetTensorMutableData failed");
    }
    if (info) api->ReleaseTensorTypeAndShapeInfo(info);
    return data;
}

JNIEXPORT jintArray JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_outInts(
        JNIEnv *jni, jobject self, jlong handle, jstring jname, jint idx) {
    Env *e = (Env *)(intptr_t)handle;
    OrtTensorTypeAndShapeInfo *info = NULL;
    Graph *g = graphOf(jni, e, jname, idx, &info);
    jintArray result = NULL;
    size_t count = 0;
    void *data = NULL;
    if (!g) return NULL;
    { ONNXTensorElementDataType t = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
      if (e->api->GetTensorElementType(info, &t) != NULL || t != TYPE_INT32) { fail(jni, "output is not int32"); goto done; } }
    e->api->ReleaseTensorTypeAndShapeInfo(info); info = NULL;
    data = mutableData(jni, e, g->outs[idx], &count);
    if (!data || (*jni)->ExceptionCheck(jni)) goto done;
    result = (*jni)->NewIntArray(jni, (jsize)count);
    if (result) (*jni)->SetIntArrayRegion(jni, result, 0, (jsize)count, (const jint *)data);
done:
    if (info) e->api->ReleaseTensorTypeAndShapeInfo(info);
    return result;
}

JNIEXPORT jfloatArray JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_outFloats(
        JNIEnv *jni, jobject self, jlong handle, jstring jname, jint idx) {
    Env *e = (Env *)(intptr_t)handle;
    OrtTensorTypeAndShapeInfo *info = NULL;
    Graph *g = graphOf(jni, e, jname, idx, &info);
    jfloatArray result = NULL;
    size_t count = 0;
    void *data = NULL;
    if (!g) return NULL;
    { ONNXTensorElementDataType t = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
      if (e->api->GetTensorElementType(info, &t) != NULL || t != TYPE_FLOAT) { fail(jni, "output is not float"); goto done; } }
    e->api->ReleaseTensorTypeAndShapeInfo(info); info = NULL;
    data = mutableData(jni, e, g->outs[idx], &count);
    if (!data || (*jni)->ExceptionCheck(jni)) goto done;
    result = (*jni)->NewFloatArray(jni, (jsize)count);
    if (result) (*jni)->SetFloatArrayRegion(jni, result, 0, (jsize)count, (const jfloat *)data);
done:
    if (info) e->api->ReleaseTensorTypeAndShapeInfo(info);
    return result;
}

/** [1,S,D] 或 [S,D] 的 float 张量取末步 D 个值（global_hidden 的最后一步） */
JNIEXPORT jfloatArray JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_lastStep(
        JNIEnv *jni, jobject self, jlong handle, jstring jname, jint idx) {
    Env *e = (Env *)(intptr_t)handle;
    OrtTensorTypeAndShapeInfo *info = NULL;
    Graph *g = graphOf(jni, e, jname, idx, &info);
    jfloatArray result = NULL;
    size_t count = 0, rank = 0;
    int64_t dims[MAX_RANK] = {0};
    void *data = NULL;
    if (!g) return NULL;
    { ONNXTensorElementDataType t = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
      if (e->api->GetTensorElementType(info, &t) != NULL || t != TYPE_FLOAT) { fail(jni, "hidden is not float"); goto done; } }
    if (e->api->GetDimensionsCount(info, &rank) != NULL || rank < 2 || rank > 3) { fail(jni, "hidden rank invalid"); goto done; }
    if (e->api->GetDimensions(info, dims, rank) != NULL || dims[rank - 1] < 1) { fail(jni, "hidden dims invalid"); goto done; }
    data = mutableData(jni, e, g->outs[idx], &count);
    if (!data || (*jni)->ExceptionCheck(jni)) goto done;
    size_t d = (size_t)dims[rank - 1];
    result = (*jni)->NewFloatArray(jni, (jsize)d);
    if (result) (*jni)->SetFloatArrayRegion(jni, result, 0, (jsize)d, (const jfloat *)data + (count - d));
done:
    if (info) e->api->ReleaseTensorTypeAndShapeInfo(info);
    return result;
}

/** 标量 int32 / int64 输出 → jint（audio_lengths 等） */
JNIEXPORT jint JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_outScalarInt(
        JNIEnv *jni, jobject self, jlong handle, jstring jname, jint idx) {
    Env *e = (Env *)(intptr_t)handle;
    OrtTensorTypeAndShapeInfo *info = NULL;
    Graph *g = graphOf(jni, e, jname, idx, &info);
    jint result = -1;
    size_t count = 0;
    void *data = NULL;
    ONNXTensorElementDataType t = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
    if (!g) return -1;
    if (e->api->GetTensorElementType(info, &t) != NULL || (t != TYPE_INT32 && t != ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64)) { fail(jni, "scalar is not int"); goto done; }
    data = mutableData(jni, e, g->outs[idx], &count);
    if (!data || (*jni)->ExceptionCheck(jni)) goto done;
    if (count < 1) { fail(jni, "scalar is empty"); goto done; }
    result = (t == TYPE_INT32) ? (jint)((const int32_t *)data)[0] : (jint)((const int64_t *)data)[0];
done:
    if (info) e->api->ReleaseTensorTypeAndShapeInfo(info);
    return result;
}

JNIEXPORT void JNICALL Java_com_yousheng_live_engine_tts_moss_OrtGraphNative_close(
        JNIEnv *jni, jobject self, jlong handle) {
    destroy((Env *)(intptr_t)handle);
}