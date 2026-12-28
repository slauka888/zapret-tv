#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <getopt.h>
#include <jni.h>
#include <netinet/in.h>
#include <netinet/ip.h>
#include <netinet/ip_icmp.h>
#include <netinet/udp.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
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

/* ------------------------------------------------------------------ */
/* QUIC/UDP 443 blocker with ICMP Port Unreachable                    */
/* ------------------------------------------------------------------ */

static pthread_t quic_blocker_thread_id;
static volatile int quic_blocker_running = 0;
static int quic_blocker_tun_fd = -1;
static int quic_blocker_sock_fd = -1;

/* Проверяет, является ли пакет UDP с destination port 443 */
static int is_udp_443(const uint8_t *buf, int len)
{
    if (len < 28) return 0; /* IPv4 header (20) + UDP header (8) minimum */
    if ((buf[0] >> 4) != 4) return 0;           /* not IPv4 */
    uint8_t ihl = (buf[0] & 0x0F) * 4;
    if (ihl < 20 || len < ihl + 8) return 0;
    if (buf[9] != 17) return 0;                 /* not UDP */
    uint16_t dst_port = ((uint16_t)buf[ihl + 2] << 8) | buf[ihl + 3];
    return dst_port == 443 ? 1 : 0;
}

/* Вычисляет checksum Internet Checksum (RFC 1071) */
static uint16_t checksum(const uint8_t *data, int len)
{
    uint32_t sum = 0;
    int i;
    for (i = 0; i + 1 < len; i += 2) {
        sum += ((uint32_t)data[i] << 8) | data[i + 1];
    }
    if (i < len) sum += ((uint32_t)data[i] << 8);
    while (sum >> 16) sum = (sum & 0xFFFF) + (sum >> 16);
    return (uint16_t)~sum;
}

/* Отправляет ICMP Destination Port Unreachable (Type 3, Code 3) обратно в TUN */
static void send_icmp_port_unreachable(int tun_fd, const uint8_t *orig_buf, int orig_len)
{
    uint8_t pkt[65535];
    int pkt_len;

    /* Внешний IPv4 заголовок ICMP-пакета */
    pkt[0] = 0x45;           /* Version 4, IHL 5 */
    pkt[1] = 0x00;           /* DSCP/ECN */
    pkt[2] = 0x00;           /* Total length (set below) */
    pkt[3] = 0x00;
    pkt[4] = 0x00;           /* Identification */
    pkt[5] = 0x00;
    pkt[6] = 0x00;           /* Flags/Fragment */
    pkt[7] = 0x00;
    pkt[8] = 64;             /* TTL */
    pkt[9] = 1;              /* Protocol: ICMP */
    pkt[10] = 0x00;          /* Checksum (set below) */
    pkt[11] = 0x00;
    /* Source: наш TUN-адрес 10.10.10.10 */
    pkt[12] = 10; pkt[13] = 10; pkt[14] = 10; pkt[15] = 10;
    /* Destination: источник оригинального пакета */
    memcpy(pkt + 16, orig_buf + 12, 4);

    /* ICMP заголовок */
    pkt[20] = 3;             /* Type: Destination Unreachable */
    pkt[21] = 3;             /* Code: Port Unreachable */
    pkt[22] = 0x00;          /* Checksum (set below) */
    pkt[23] = 0x00;
    pkt[24] = 0x00; pkt[25] = 0x00; pkt[26] = 0x00; pkt[27] = 0x00; /* Unused */

    /* Оригинальный IP-заголовок + первые 8 байт данных */
    int orig_copy_len = orig_len;
    if (orig_copy_len > (int)sizeof(pkt) - 28) orig_copy_len = (int)sizeof(pkt) - 28;
    memcpy(pkt + 28, orig_buf, orig_copy_len);

    pkt_len = 28 + orig_copy_len;

    /* Длина внешнего IP-пакета */
    pkt[2] = (uint8_t)((pkt_len >> 8) & 0xFF);
    pkt[3] = (uint8_t)(pkt_len & 0xFF);

    /* ICMP checksum (псевдо-заголовок не нужен для ICMP) */
    uint16_t icmp_sum = checksum(pkt + 20, pkt_len - 20);
    pkt[22] = (uint8_t)((icmp_sum >> 8) & 0xFF);
    pkt[23] = (uint8_t)(icmp_sum & 0xFF);

    /* Внешний IP checksum */
    uint16_t ip_sum = checksum(pkt, 20);
    pkt[10] = (uint8_t)((ip_sum >> 8) & 0xFF);
    pkt[11] = (uint8_t)(ip_sum & 0xFF);

    write(tun_fd, pkt, pkt_len);
}

/* Поток-переадресатор между TUN и туннельной библиотекой.
 * Читает из TUN, блокирует UDP 443 (ICMP Port Unreachable),
 * всё остальное пробрасывает в sock_fd (к туннелю).
 * Ответы из sock_fd пишут обратно в TUN. */
static void *quic_blocker_run(void *arg)
{
    (void)arg;
    uint8_t buf[65535];
    struct pollfd pfd[2];

    pfd[0].fd = quic_blocker_tun_fd;
    pfd[0].events = POLLIN;
    pfd[1].fd = quic_blocker_sock_fd;
    pfd[1].events = POLLIN;

    while (quic_blocker_running) {
        int ret = poll(pfd, 2, 1000);
        if (ret <= 0) continue;

        if (pfd[0].revents & POLLIN) {
            ssize_t n = read(quic_blocker_tun_fd, buf, sizeof(buf));
            if (n > 0) {
                if (is_udp_443(buf, (int)n)) {
                    send_icmp_port_unreachable(quic_blocker_tun_fd, buf, (int)n);
                    /* Оригинальный UDP-пакет не пересылаем — дропаем */
                } else {
                    write(quic_blocker_sock_fd, buf, (size_t)n);
                }
            }
        }

        if (pfd[1].revents & POLLIN) {
            ssize_t n = read(quic_blocker_sock_fd, buf, sizeof(buf));
            if (n > 0) {
                write(quic_blocker_tun_fd, buf, (size_t)n);
            }
        }
    }

    return NULL;
}

JNIEXPORT jint JNICALL
Java_com_zapret_tv_core_NativeEngine_nativeStartTunnelWithQuicBlock(
        JNIEnv *env, jobject thiz, jstring config, jint tun_fd, jint block_quic)
{
    if (!block_quic) {
        return Java_com_zapret_tv_core_NativeEngine_nativeStartTunnel(env, thiz, config, tun_fd);
    }

    (void)thiz;
    pthread_once(&tunnel_once, load_tunnel);
    if (!tunnel_main || !tunnel_quit) {
        return -1;
    }

    /* Создаём связанную пару сокетов для ретрансляции между TUN и туннелем */
    int sv[2];
    if (socketpair(AF_UNIX, SOCK_STREAM, 0, sv) != 0) {
        LOG(LOG_E, "socketpair failed: %s\n", strerror(errno));
        return -1;
    }

    quic_blocker_tun_fd = (int)tun_fd;
    quic_blocker_sock_fd = sv[0];  /* Java-сторона читает/пишет sv[0] */
    quic_blocker_running = 1;
    if (pthread_create(&quic_blocker_thread_id, NULL, quic_blocker_run, NULL) != 0) {
        quic_blocker_running = 0;
        close(sv[0]);
        close(sv[1]);
        return -1;
    }

    /* Туннель читает/пишет sv[1] */
    const char *config_str = (*env)->GetStringUTFChars(env, config, NULL);
    if (!config_str) {
        quic_blocker_running = 0;
        pthread_join(quic_blocker_thread_id, NULL);
        close(sv[0]);
        close(sv[1]);
        return -1;
    }
    unsigned int config_len = (unsigned int)(*env)->GetStringUTFLength(env, config);
    int result = tunnel_main((const unsigned char *)config_str, config_len, sv[1]);
    (*env)->ReleaseStringUTFChars(env, config, config_str);

    quic_blocker_running = 0;
    pthread_join(quic_blocker_thread_id, NULL);
    close(sv[0]);
    close(sv[1]);
    return result;
}
