/*
 * Lightweight per-connection telemetry for Zapret TV.
 *
 * The ByeDPI event loop is single threaded, so telemetry state that lives on
 * struct eval needs no locking. Events are newline-delimited JSON objects
 * written atomically (short writes only) to a non-blocking pipe that the
 * Android layer drains on a dedicated reader thread.
 */
#include "telemetry.h"

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "byedpi/conev.h"

volatile int zapret_stop_flag = 0;

static int tel_fd = -1;
static uint64_t tel_next_id = 1;

void tel_set_fd(int fd)
{
    tel_fd = fd;
}

void tel_close_fd(void)
{
    /* The descriptor is owned by the Kotlin ParcelFileDescriptor; only stop
     * using it here so it is never closed twice. */
    tel_fd = -1;
}

void tel_reset_session(void)
{
    tel_next_id = 1;
}

static uint64_t wall_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)(ts.tv_nsec / 1000000L);
}

static uint64_t mono_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)(ts.tv_nsec / 1000000L);
}

static void tel_write(const char *buf, size_t len)
{
    int fd = tel_fd;
    if (fd < 0) {
        return;
    }
    /* Non-blocking descriptor: if the Java reader is behind, drop the event
     * instead of stalling the proxy's event loop. */
    ssize_t n = write(fd, buf, len);
    (void)n;
}

void tel_ensure(struct eval *client)
{
    if (!client) {
        return;
    }
    if (client->tel_id == 0) {
        client->tel_id = tel_next_id++;
        client->tel_ts = mono_ms();
        client->tel_wall_ts = wall_ms();
        client->tel_up = 0;
        client->tel_down = 0;
        client->tel_status = TEL_ST_CONNECTING;
        client->tel_host_sent = false;
    }
}

static void addr_ip_port(const union sockaddr_u *dst, char *ip, size_t ip_len, unsigned *port)
{
    ip[0] = 0;
    *port = 0;
    if (!dst) {
        return;
    }
    if (dst->sa.sa_family == AF_INET) {
        inet_ntop(AF_INET, &dst->in.sin_addr, ip, (socklen_t)ip_len);
        *port = ntohs(dst->in.sin_port);
    } else if (dst->sa.sa_family == AF_INET6) {
        inet_ntop(AF_INET6, &dst->in6.sin6_addr, ip, (socklen_t)ip_len);
        *port = ntohs(dst->in6.sin6_port);
    }
}

void tel_new_tcp(struct eval *client, const union sockaddr_u *dst)
{
    if (!client || tel_fd < 0) {
        return;
    }
    tel_ensure(client);
    char ip[INET6_ADDRSTRLEN];
    unsigned port;
    addr_ip_port(dst, ip, sizeof(ip), &port);
    char buf[256];
    int n = snprintf(buf, sizeof(buf),
        "{\"t\":\"n\",\"id\":%llu,\"ip\":\"%s\",\"port\":%u,\"proto\":\"tcp\",\"ts\":%llu}\n",
        (unsigned long long)client->tel_id, ip, port,
        (unsigned long long)client->tel_wall_ts);
    if (n > 0) {
        tel_write(buf, (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1);
    }
}

void tel_host(struct eval *client, const char *host, int len)
{
    if (!client || client->tel_id == 0 || client->tel_host_sent || tel_fd < 0) {
        return;
    }
    if (!host || len <= 0) {
        return;
    }
    if (len > 255) {
        len = 255;
    }
    char clean[256];
    int out = 0;
    for (int i = 0; i < len; i++) {
        unsigned char c = (unsigned char)host[i];
        if (c == '"' || c == '\\') {
            if (out + 2 >= (int)sizeof(clean)) break;
            clean[out++] = '\\';
            clean[out++] = (char)c;
        } else if (c < 0x20 || c > 0x7e) {
            if (out + 1 >= (int)sizeof(clean)) break;
            clean[out++] = '?';
        } else {
            if (out + 1 >= (int)sizeof(clean)) break;
            clean[out++] = (char)c;
        }
    }
    clean[out] = 0;
    client->tel_host_sent = true;
    char buf[400];
    int n = snprintf(buf, sizeof(buf), "{\"t\":\"h\",\"id\":%llu,\"host\":\"%s\"}\n",
        (unsigned long long)client->tel_id, clean);
    if (n > 0) {
        tel_write(buf, (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1);
    }
}

void tel_open(struct eval *client)
{
    if (!client || client->tel_id == 0) {
        return;
    }
    if (client->tel_status == TEL_ST_OPEN) {
        return;
    }
    client->tel_status = TEL_ST_OPEN;
    char buf[128];
    int n = snprintf(buf, sizeof(buf), "{\"t\":\"s\",\"id\":%llu,\"st\":\"open\"}\n",
        (unsigned long long)client->tel_id);
    if (n > 0) {
        tel_write(buf, (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1);
    }
}

void tel_detect(struct eval *client, int type)
{
    if (!client || client->tel_id == 0) {
        return;
    }
    if (client->tel_detect == 0) {
        client->tel_detect = type;
    }
    client->tel_status = TEL_ST_CONNECTING;
    char buf[128];
    int n = snprintf(buf, sizeof(buf), "{\"t\":\"d\",\"id\":%llu,\"r\":%d}\n",
        (unsigned long long)client->tel_id, type);
    if (n > 0) {
        tel_write(buf, (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1);
    }
}

void tel_fail(struct eval *client, const char *reason)
{
    if (!client || client->tel_id == 0) {
        return;
    }
    if (client->tel_status == TEL_ST_FAILED) {
        return;
    }
    client->tel_status = TEL_ST_FAILED;
    char clean[32];
    int out = 0;
    if (reason) {
        for (int i = 0; reason[i] && out < (int)sizeof(clean) - 1; i++) {
            unsigned char c = (unsigned char)reason[i];
            clean[out++] = (c >= 0x20 && c <= 0x7a && c != '"' && c != '\\') ? (char)c : '_';
        }
    }
    clean[out] = 0;
    char buf[160];
    int n = snprintf(buf, sizeof(buf), "{\"t\":\"s\",\"id\":%llu,\"st\":\"fail\",\"err\":\"%s\"}\n",
        (unsigned long long)client->tel_id, clean);
    if (n > 0) {
        tel_write(buf, (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1);
    }
}

void tel_on_close(struct eval *client)
{
    if (!client || client->tel_id == 0) {
        return;
    }
    if (client->tel_status == TEL_ST_CLOSED) {
        return;
    }
    uint8_t prev = client->tel_status;
    client->tel_status = TEL_ST_CLOSED;
    uint64_t dur = mono_ms() - client->tel_ts;
    const char *st = "closed";
    if (prev == TEL_ST_FAILED) {
        st = "failed";
    } else if (prev == TEL_ST_CONNECTING) {
        st = "aborted";
    } else if (prev == TEL_ST_OPEN) {
        st = "ok";
    }
    char buf[256];
    int n = snprintf(buf, sizeof(buf),
        "{\"t\":\"x\",\"id\":%llu,\"up\":%llu,\"down\":%llu,\"dur\":%llu,\"st\":\"%s\"}\n",
        (unsigned long long)client->tel_id,
        (unsigned long long)client->tel_up,
        (unsigned long long)client->tel_down,
        (unsigned long long)dur, st);
    if (n > 0) {
        tel_write(buf, (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1);
    }
}

void tel_udp_out(struct eval *client, const union sockaddr_u *dst, size_t bytes)
{
    if (!client || tel_fd < 0) {
        return;
    }
    if (client->tel_id == 0) {
        tel_ensure(client);
        client->tel_status = TEL_ST_OPEN;
        char ip[INET6_ADDRSTRLEN];
        unsigned port;
        addr_ip_port(dst, ip, sizeof(ip), &port);
        char buf[256];
        int n = snprintf(buf, sizeof(buf),
            "{\"t\":\"n\",\"id\":%llu,\"ip\":\"%s\",\"port\":%u,\"proto\":\"udp\",\"ts\":%llu}\n",
            (unsigned long long)client->tel_id, ip, port,
            (unsigned long long)client->tel_wall_ts);
        if (n > 0) {
            tel_write(buf, (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1);
        }
    }
    client->tel_up += bytes;
}

void tel_udp_in(struct eval *client, size_t bytes)
{
    if (!client || client->tel_id == 0) {
        return;
    }
    client->tel_down += bytes;
}
