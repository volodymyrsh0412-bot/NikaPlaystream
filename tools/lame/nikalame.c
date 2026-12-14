/* Ніка Плейстрім: MP3 через LAME (JNI для ua.nika.playstream.Mp3). Моно або стерео. */
#include <jni.h>
#include <stdint.h>
#include "lame.h"

JNIEXPORT jlong JNICALL Java_ua_nika_playstream_Mp3_init(JNIEnv *e, jclass c, jint rate, jint channels, jint kbps) {
    lame_global_flags *g = lame_init();
    if (!g) return 0;
    lame_set_in_samplerate(g, rate);
    lame_set_out_samplerate(g, rate);
    lame_set_num_channels(g, channels);
    lame_set_mode(g, channels == 1 ? MONO : JOINT_STEREO);
    lame_set_brate(g, kbps);
    lame_set_quality(g, 5);
    if (lame_init_params(g) < 0) {
        lame_close(g);
        return 0;
    }
    return (jlong) (intptr_t) g;
}

/* pcm: 16 біт, для стерео — по черзі лівий і правий; n — кількість відліків на один канал. */
JNIEXPORT jint JNICALL Java_ua_nika_playstream_Mp3_encode(JNIEnv *e, jclass c, jlong h, jint channels, jshortArray pcm, jint n, jbyteArray out) {
    lame_global_flags *g = (lame_global_flags *) (intptr_t) h;
    jshort *p = (*e)->GetShortArrayElements(e, pcm, NULL);
    jbyte *o = (*e)->GetByteArrayElements(e, out, NULL);
    int size = (*e)->GetArrayLength(e, out);
    int r;
    if (channels == 1) r = lame_encode_buffer(g, p, p, n, (unsigned char *) o, size);
    else r = lame_encode_buffer_interleaved(g, p, n, (unsigned char *) o, size);
    (*e)->ReleaseShortArrayElements(e, pcm, p, JNI_ABORT);
    (*e)->ReleaseByteArrayElements(e, out, o, 0);
    return r;
}

JNIEXPORT jint JNICALL Java_ua_nika_playstream_Mp3_flush(JNIEnv *e, jclass c, jlong h, jbyteArray out) {
    jbyte *o = (*e)->GetByteArrayElements(e, out, NULL);
    int size = (*e)->GetArrayLength(e, out);
    int r = lame_encode_flush((lame_global_flags *) (intptr_t) h, (unsigned char *) o, size);
    (*e)->ReleaseByteArrayElements(e, out, o, 0);
    return r;
}

JNIEXPORT void JNICALL Java_ua_nika_playstream_Mp3_close(JNIEnv *e, jclass c, jlong h) {
    lame_close((lame_global_flags *) (intptr_t) h);
}
