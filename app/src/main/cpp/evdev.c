// Reads keyboards through Linux evdev and types on a virtual one through uinput. Used by direct/Server.kt only, which
// runs with the permissions of adb's shell; an app may not open these files. Errors are returned as negative errno.
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <stdbool.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#define FN(type, name) JNIEXPORT type JNICALL Java_dev_andkarabiner_app_direct_Evdev_##name
#define BYTES(max) ((max) / 8 + 1)
#define MAX_EVENTS 64

static bool has(const unsigned char *bits, int bit) { return bits[bit / 8] >> (bit % 8) & 1; }

FN(jint, open)(JNIEnv *env, jobject self, jstring path) {
    (void)self;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    if (!p) return -ENOMEM;
    int fd = open(p, O_RDWR | O_CLOEXEC);
    if (fd < 0 && errno == EACCES) fd = open(p, O_RDONLY | O_CLOEXEC);
    int result = fd < 0 ? -errno : fd;
    (*env)->ReleaseStringUTFChars(env, path, p);
    return result;
}

FN(void, close)(JNIEnv *env, jobject self, jint fd) {
    (void)env, (void)self;
    close(fd);
}

FN(jstring, name)(JNIEnv *env, jobject self, jint fd) {
    (void)self;
    char name[256] = "";
    ioctl(fd, EVIOCGNAME(sizeof name - 1), name);
    // NewStringUTF aborts on malformed text, and the name comes from the device.
    for (char *c = name; *c; c++) if (*c < 0x20 || *c > 0x7e) *c = '?';
    return (*env)->NewStringUTF(env, name);
}

// bus, vendor, product, version
FN(jintArray, ids)(JNIEnv *env, jobject self, jint fd) {
    (void)self;
    struct input_id id = {0};
    ioctl(fd, EVIOCGID, &id);
    jint values[4] = {id.bustype, id.vendor, id.product, id.version};
    jintArray out = (*env)->NewIntArray(env, 4);
    if (out) (*env)->SetIntArrayRegion(env, out, 0, 4, values);
    return out;
}

FN(jboolean, hasKey)(JNIEnv *env, jobject self, jint fd, jint code) {
    (void)env, (void)self;
    unsigned char bits[BYTES(KEY_MAX)] = {0};
    return code <= KEY_MAX && ioctl(fd, EVIOCGBIT(EV_KEY, sizeof bits), bits) >= 0 && has(bits, code);
}

FN(jboolean, anyKeyDown)(JNIEnv *env, jobject self, jint fd) {
    (void)env, (void)self;
    unsigned char bits[BYTES(KEY_MAX)] = {0};
    if (ioctl(fd, EVIOCGKEY(sizeof bits), bits) < 0) return false;
    for (size_t i = 0; i < sizeof bits; i++) if (bits[i]) return true;
    return false;
}

FN(jint, grab)(JNIEnv *env, jobject self, jint fd, jboolean on) {
    (void)env, (void)self;
    return ioctl(fd, EVIOCGRAB, on ? 1 : 0) < 0 ? -errno : 0;
}

static void copy_codes(int from, int to, int type, int max, unsigned long request) {
    unsigned char bits[BYTES(KEY_MAX)] = {0};
    if (ioctl(from, EVIOCGBIT(type, BYTES(max)), bits) < 0) return;
    for (int code = 0; code <= max; code++) if (has(bits, code)) ioctl(to, request, code);
}

// A virtual keyboard with the abilities of `source`, plus `keys`.
FN(jint, clone)(JNIEnv *env, jobject self, jint source, jstring name, jintArray keys) {
    (void)self;
    int fd = open("/dev/uinput", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return -errno;

    unsigned char types[BYTES(EV_MAX)] = {0}, props[BYTES(INPUT_PROP_MAX)] = {0};
    ioctl(source, EVIOCGBIT(0, sizeof types), types);
    ioctl(source, EVIOCGPROP(sizeof props), props);
    for (int i = 0; i <= INPUT_PROP_MAX; i++) if (has(props, i)) ioctl(fd, UI_SET_PROPBIT, i);
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    copy_codes(source, fd, EV_KEY, KEY_MAX, UI_SET_KEYBIT);
    if (has(types, EV_MSC)) {
        ioctl(fd, UI_SET_EVBIT, EV_MSC);
        copy_codes(source, fd, EV_MSC, MSC_MAX, UI_SET_MSCBIT);
    }
    if (has(types, EV_REL)) {
        ioctl(fd, UI_SET_EVBIT, EV_REL);
        copy_codes(source, fd, EV_REL, REL_MAX, UI_SET_RELBIT);
    }
    if (has(types, EV_ABS)) {
        unsigned char bits[BYTES(ABS_MAX)] = {0};
        ioctl(source, EVIOCGBIT(EV_ABS, sizeof bits), bits);
        ioctl(fd, UI_SET_EVBIT, EV_ABS);
        for (int code = 0; code <= ABS_MAX; code++) {
            struct uinput_abs_setup abs = {.code = code};
            if (has(bits, code) && ioctl(source, EVIOCGABS(code), &abs.absinfo) >= 0) ioctl(fd, UI_ABS_SETUP, &abs);
        }
    }
    jsize count = (*env)->GetArrayLength(env, keys);
    for (jsize i = 0; i < count; i++) {
        jint code;
        (*env)->GetIntArrayRegion(env, keys, i, 1, &code);
        ioctl(fd, UI_SET_KEYBIT, code);
    }

    struct uinput_setup setup = {0};
    ioctl(source, EVIOCGID, &setup.id);
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    if (n) {
        snprintf(setup.name, sizeof setup.name, "%s", n);
        (*env)->ReleaseStringUTFChars(env, name, n);
    }
    if (ioctl(fd, UI_DEV_SETUP, &setup) < 0 || ioctl(fd, UI_DEV_CREATE) < 0) {
        int error = errno;
        close(fd);
        return -error;
    }
    return fd;
}

// Blocks for input, then fills `out` with (type, code, value) triples and returns how many.
FN(jint, read)(JNIEnv *env, jobject self, jint fd, jintArray out) {
    (void)self;
    struct input_event events[MAX_EVENTS];
    ssize_t size;
    do size = read(fd, events, sizeof events); while (size < 0 && errno == EINTR);
    if (size < 0) return -errno;
    int count = (int)(size / (ssize_t)sizeof events[0]);
    if (count > (*env)->GetArrayLength(env, out) / 3) return -EINVAL;
    for (int i = 0; i < count; i++) {
        jint triple[3] = {events[i].type, events[i].code, events[i].value};
        (*env)->SetIntArrayRegion(env, out, 3 * i, 3, triple);
    }
    return count;
}

FN(jint, write)(JNIEnv *env, jobject self, jint fd, jintArray in) {
    (void)self;
    struct input_event events[MAX_EVENTS];
    jsize count = (*env)->GetArrayLength(env, in) / 3;
    if (count > MAX_EVENTS) return -EINVAL;
    memset(events, 0, sizeof events);
    for (jsize i = 0; i < count; i++) {
        jint triple[3];
        (*env)->GetIntArrayRegion(env, in, 3 * i, 3, triple);
        events[i].type = (unsigned short)triple[0];
        events[i].code = (unsigned short)triple[1];
        events[i].value = triple[2];
    }
    return write(fd, events, (size_t)count * sizeof events[0]) < 0 ? -errno : 0;
}
