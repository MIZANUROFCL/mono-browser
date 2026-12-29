//go:build android

#include <jni.h>

extern int monoStart(char *conf, char *addresses, char *dns, int mtu);
extern void monoStop(void);
extern int monoHeard(void);
extern void monoMoved(void);

JNIEXPORT jint JNICALL Java_app_mono_browser_Native_start(JNIEnv *e, jclass c, jstring conf, jstring addresses, jstring dns, jint mtu)
{
	const char *a = (*e)->GetStringUTFChars(e, conf, 0), *b = (*e)->GetStringUTFChars(e, addresses, 0), *d = (*e)->GetStringUTFChars(e, dns, 0);
	int r = a && b && d ? monoStart((char *)a, (char *)b, (char *)d, mtu) : -1;
	if (a) (*e)->ReleaseStringUTFChars(e, conf, a);
	if (b) (*e)->ReleaseStringUTFChars(e, addresses, b);
	if (d) (*e)->ReleaseStringUTFChars(e, dns, d);
	return r;
}

JNIEXPORT void JNICALL Java_app_mono_browser_Native_stop(JNIEnv *e, jclass c) { monoStop(); }
JNIEXPORT jboolean JNICALL Java_app_mono_browser_Native_answered(JNIEnv *e, jclass c) { return monoHeard(); }
JNIEXPORT void JNICALL Java_app_mono_browser_Native_rebind(JNIEnv *e, jclass c) { monoMoved(); }
