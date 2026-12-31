/* SPDX-License-Identifier: Apache-2.0
 *
 * Copyright © 2017-2021 Jason A. Donenfeld <Jason@zx2c4.com>. All Rights Reserved.
 */

#include <jni.h>
#include <stdint.h>

struct go_string { const char *str; long n; };
extern int32_t wgDemarrer(int32_t fd, struct go_string reglages, struct go_string regles);
extern void wgArreter(void);
extern void wgMesurer(int64_t *sortie);

#define NATIVE(type, nom) JNIEXPORT type JNICALL Java_org_katakomba_android_WireGuard_##nom

NATIVE(jint, allumer)(JNIEnv *env, jobject o, jint fd, jstring reglages, jstring regles)
{
	const char *a = (*env)->GetStringUTFChars(env, reglages, 0);
	const char *b = (*env)->GetStringUTFChars(env, regles, 0);
	jint r = wgDemarrer(fd,
		(struct go_string){ a, (*env)->GetStringUTFLength(env, reglages) },
		(struct go_string){ b, (*env)->GetStringUTFLength(env, regles) });
	(*env)->ReleaseStringUTFChars(env, reglages, a);
	(*env)->ReleaseStringUTFChars(env, regles, b);
	return r;
}

NATIVE(void, eteindre)(JNIEnv *env, jobject o)
{
	wgArreter();
}

NATIVE(jlongArray, lire)(JNIEnv *env, jobject o)
{
	int64_t m[3] = {0};
	wgMesurer(m);
	jlongArray r = (*env)->NewLongArray(env, 3);
	if (r)
		(*env)->SetLongArrayRegion(env, r, 0, 3, (const jlong *)m);
	return r;
}
