#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <getopt.h>
#include <jni.h>
#include <pthread.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "byedpi/error.h"
#include "byedpi/params.h"
#include "telemetry.h"

extern int main(int argc, char **argv);
extern int server_fd;

static struct params baseline_params;
static int baseline_ready;
static pthread_mutex_t proxy_lock = PTHREAD_MUTEX_INITIALIZER;
static volatile int proxy_running;

/* main.c is compiled with DAEMON support; daemonizing a JVM process is not
 * supported, so -D fails cleanly (we never pass it anyway). */
int __wrap_daemon(int nochdir, int noclose)
{
    (void)nochdir;
    (void)noclose;
    errno = EPERM;
    return -1;
}

/* ------------------------------------------------------------------ */
/* hev-socks5-tunnel bridge (the prebuilt MIT library is dlopen'ed)    */
/* ------------------------------------------------------------------ */

static pthread_once_t tunnel_once = PTHREAD_ONCE_INIT;
static int (*tunnel_main)(const unsigned char *, unsigned int, int);
static void (*tunnel_quit)(void);

/*
 * hev_socks5_tunnel_quit() busy-waits (100 ms sleeps) for the tunnel event
 * pipe to appear and only then signals the tunnel. If the tunnel already
 * exited (or never started), that wait never ends. Guard the call and run it
 * on a detached helper thread so cleanup can never block a worker or the
 * Android main thread.
 */
static pthread_mutex_t tunnel_lock = PTHREAD_MUTEX_INITIALIZER;
static int tunnel_active;
static int tunnel_stop_sent;

static void *tunnel_quit_thread(void *arg)
{
    void (*quit_fn)(void) = (void (*)(void))arg;
    quit_fn();
    return NULL;
}

static void load_tunnel(void)
{
    void *library = dlopen("libhev-socks5-tunnel.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) {
        LOG(LOG_E, "failed to load tunnel: %s\n", dlerror());
        return;
    }
    tunnel_main = (int (*)(const unsigned char *, unsigned int, int))
        dlsym(library, "hev_socks5_tunnel_main_from_str");
    tunnel_quit = (void (*)(void))
        dlsym(library, "hev_socks5_tunnel_quit");
}

/* ------------------------------------------------------------------ */
/* JNI_OnLoad: capture the pristine ByeDPI params before any runs      */
/* ------------------------------------------------------------------ */

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved)
{
    (void)vm;
    (void)reserved;
    pthread_mutex_lock(&proxy_lock);
    if (!baseline_ready) {
        baseline_params = params;
        baseline_ready = 1;
    }
    pthread_mutex_unlock(&proxy_lock);
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_com_zapret_tv_core_NativeEngine_nativeStartProxy(
        JNIEnv *env, jobject thiz, jobjectArray args, jint event_fd)
{
    (void)thiz;
    pthread_mutex_lock(&proxy_lock);
    if (proxy_running) {
        pthread_mutex_unlock(&proxy_lock);
        return -2;
    }
    proxy_running = 1;
    if (!baseline_ready) {
        baseline_params = params;
        baseline_ready = 1;
    }
    pthread_mutex_unlock(&proxy_lock);

    signal(SIGPIPE, SIG_IGN);

    int argc = args ? (*env)->GetArrayLength(env, args) : 0;
    char **argv = calloc((size_t)argc + 2, sizeof(char *));
    int result = -1;
    if (!argv) {
        goto done;
    }
    argv[0] = strdup("zapret-tv");
    if (!argv[0]) {
        goto cleanup;
    }
    for (int i = 0; i < argc; i++) {
        jstring arg = (jstring)(*env)->GetObjectArrayElement(env, args, i);
        if (!arg) {
            goto cleanup;
        }
        const char *utf = (*env)->GetStringUTFChars(env, arg, NULL);
        if (utf) {
            argv[i + 1] = strdup(utf);
            (*env)->ReleaseStringUTFChars(env, arg, utf);
        }
        (*env)->DeleteLocalRef(env, arg);
        if (!argv[i + 1]) {
            goto cleanup;
        }
    }

    /* Reset ByeDPI's global configuration for an in-process restart. */
    pthread_mutex_lock(&proxy_lock);
    params = baseline_params;
    server_fd = -1;
    optind = 1;
    optreset = 1;
    pthread_mutex_unlock(&proxy_lock);

    zapret_stop_flag = 0;
    tel_reset_session();
    if (event_fd >= 0) {
        int flags = fcntl(event_fd, F_GETFL, 0);
        if (flags >= 0) {
            fcntl(event_fd, F_SETFL, flags | O_NONBLOCK);
        }
    }
    tel_set_fd(event_fd >= 0 ? event_fd : -1);

    result = main(argc + 1, argv);

    tel_close_fd();

cleanup:
    if (argv) {
        for (int i = 0; i <= argc; i++) {
            free(argv[i]);
        }
        free(argv);
    }
done:
    pthread_mutex_lock(&proxy_lock);
    proxy_running = 0;
    server_fd = -1;
    pthread_mutex_unlock(&proxy_lock);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_zapret_tv_core_NativeEngine_nativeStopProxy(JNIEnv *env, jobject thiz)
{
    (void)env;
    (void)thiz;
    pthread_mutex_lock(&proxy_lock);
    int fd = server_fd;
    int running = proxy_running;
    int result = -1;
    if (running) {
        zapret_stop_flag = 1;
        if (fd >= 0) {
            result = shutdown(fd, SHUT_RDWR);
        } else {
            result = 0;
        }
    }
    pthread_mutex_unlock(&proxy_lock);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_zapret_tv_core_NativeEngine_nativeStartTunnel(
        JNIEnv *env, jobject thiz, jstring config, jint fd)
{
    (void)thiz;
    pthread_once(&tunnel_once, load_tunnel);
    if (!tunnel_main || !tunnel_quit) {
        return -1;
    }
    pthread_mutex_lock(&tunnel_lock);
    if (tunnel_active) {
        pthread_mutex_unlock(&tunnel_lock);
        return -3;
    }
    tunnel_active = 1;
    tunnel_stop_sent = 0;
    pthread_mutex_unlock(&tunnel_lock);

    const char *config_str = (*env)->GetStringUTFChars(env, config, NULL);
    if (!config_str) {
        pthread_mutex_lock(&tunnel_lock);
        tunnel_active = 0;
        pthread_mutex_unlock(&tunnel_lock);
        return -1;
    }
    unsigned int config_len = (unsigned int)(*env)->GetStringUTFLength(env, config);
    int result = tunnel_main((const unsigned char *)config_str, config_len, fd);
    (*env)->ReleaseStringUTFChars(env, config, config_str);

    pthread_mutex_lock(&tunnel_lock);
    tunnel_active = 0;
    pthread_mutex_unlock(&tunnel_lock);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_zapret_tv_core_NativeEngine_nativeStopTunnel(JNIEnv *env, jobject thiz)
{
    (void)env;
    (void)thiz;
    pthread_once(&tunnel_once, load_tunnel);
    if (!tunnel_quit) {
        return -1;
    }
    pthread_mutex_lock(&tunnel_lock);
    int active = tunnel_active;
    int send = active && !tunnel_stop_sent;
    if (send) {
        tunnel_stop_sent = 1;
    }
    pthread_mutex_unlock(&tunnel_lock);
    if (!active) {
        /* Nothing to stop: calling quit now could spin forever. */
        return 0;
    }
    if (!send) {
        return 0;
    }
    pthread_t th;
    if (pthread_create(&th, NULL, tunnel_quit_thread, (void *)tunnel_quit) == 0) {
        pthread_detach(th);
    }
    return 0;
}
