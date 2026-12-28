#ifndef ZAPRET_TELEMETRY_H
#define ZAPRET_TELEMETRY_H

#include <stddef.h>
#include <stdint.h>
#include <stdbool.h>

#include "byedpi/params.h"

struct eval;

/* Telemetry status values stored in eval->tel_status */
#define TEL_ST_NONE 0
#define TEL_ST_CONNECTING 1
#define TEL_ST_OPEN 2
#define TEL_ST_FAILED 3
#define TEL_ST_CLOSED 4

extern volatile int zapret_stop_flag;

void tel_set_fd(int fd);
void tel_close_fd(void);
void tel_reset_session(void);

void tel_ensure(struct eval *client);
void tel_new_tcp(struct eval *client, const union sockaddr_u *dst);
void tel_host(struct eval *client, const char *host, int len);
void tel_open(struct eval *client);
void tel_detect(struct eval *client, int type);
void tel_fail(struct eval *client, const char *reason);
void tel_on_close(struct eval *client);

void tel_udp_out(struct eval *client, const union sockaddr_u *dst, size_t bytes);
void tel_udp_in(struct eval *client, size_t bytes);

#endif
