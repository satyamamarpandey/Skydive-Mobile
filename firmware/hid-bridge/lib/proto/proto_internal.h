#ifndef PROTO_INTERNAL_H
#define PROTO_INTERNAL_H
#include "proto.h"

void proto_ev_push(proto_t *p, uint8_t code, uint32_t arg);
/* Sequencer (proto_seq.c) */
void proto_seq_reset(proto_t *p);                 /* drop queue, jobs, held-key bookkeeping (no reports) */
void proto_seq_release_all(proto_t *p);           /* reset, then three urgent neutral reports */
proto_err_t proto_seq_admit(proto_t *p, uint32_t now_ms, const proto_job_t *job);
bool proto_seq_pop(proto_t *p, uint32_t now_ms, proto_report_t *out);
bool proto_seq_deadline_passed(const proto_t *p, uint32_t now_ms);
/* True when a queued report has been due for longer than the command deadline without being taken (the output
 * was not ready): the caller drops everything, so input never plays long after it was commanded. */
bool proto_seq_stalled(proto_t *p, uint32_t now_ms);
uint32_t proto_job_duration_ms(const proto_job_t *j);
#endif
