#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
typedef struct { uint8_t *ptr; size_t len; } Response;
extern Response amp_request(const uint8_t *, size_t);
extern void amp_free(Response);
JNIEXPORT jbyteArray JNICALL Java_org_acoustixaudio_eva_importer_SoulseekNative_nativeCall(JNIEnv *env, jclass type, jbyteArray input) {
    (void)type;
    if (!input) return NULL;
    jsize count = (*env)->GetArrayLength(env,input);
    if (count <= 0 || count > 65536) return NULL;
    uint8_t *copy = malloc(count);
    if (!copy) return NULL;
    (*env)->GetByteArrayRegion(env,input,0,count,(jbyte*)copy);
    Response response = amp_request(copy,count);
    free(copy);
    jbyteArray output = (*env)->NewByteArray(env,(jsize)response.len);
    if (output) (*env)->SetByteArrayRegion(env,output,0,(jsize)response.len,(jbyte*)response.ptr);
    amp_free(response);
    return output;
}
