/*
 * ohgate — M0 probe for Amity's OpenHarmony syscall-shim route.
 *
 * Question this answers on a real Android phone:
 *   can an ordinary app process run guest code whose system calls are trapped by a
 *   seccomp filter keyed on the instruction pointer, and answered from a SIGSYS handler
 *   that re-issues allowed calls outside the trapped range?
 *
 * That is the mechanism iDroid's ikernel is built on (docs/contracts/substrate.md, S8-S10).
 * It proves the sandbox permits the mechanism; it does not run OpenHarmony.
 *
 * Output: lines prefixed "ohgate:" on stdout. Exit status 0 and a final "ohgate: ALL OK"
 * when every check passed.
 *
 * Built by native/build-ohgate.sh (static, aarch64-linux-android). Since Amity 0.2.0-alpha.1 it
 * is packaged in the APK as lib/arm64-v8a/libohgate.so and run by the home screen's gate check
 * (GateCheck.java); the APK is produced by build time, the binary is not stored in git.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <ucontext.h>
#include <unistd.h>

#ifndef SECCOMP_FILTER_FLAG_TSYNC
#define SECCOMP_FILTER_FLAG_TSYNC 1
#endif

/*
 * Traps a passing run takes: the guest section holds exactly four `svc #0` instructions
 * (guest_write, guest_getpid, guest_getuid, guest_unused), each trapped once. The host's own
 * getpid() runs outside the guest range and must not trap.
 * 0.2.0-alpha.2 checked for 5 here by mistake and reported FAILED on a phone where every
 * individual check had passed.
 */
#define EXPECTED_TRAPS 4

/*
 * Guest code. Every instruction in this section executes `svc #0` from an address inside
 * [__guest_start, __guest_end), which is what the seccomp filter matches on.
 * AAPCS64: syscall number in x8, arguments x0..x5, result in x0.
 */
__asm__(
    ".pushsection .guest.text,\"ax\",@progbits\n"
    ".balign 4\n"
    ".globl __guest_start\n"
    "__guest_start:\n"
    ".globl guest_write\n"
    ".type guest_write,@function\n"
    "guest_write:\n"
    "    mov x8, #64\n"          /* __NR_write */
    "    svc #0\n"
    "    ret\n"
    ".globl guest_getpid\n"
    ".type guest_getpid,@function\n"
    "guest_getpid:\n"
    "    mov x8, #172\n"         /* __NR_getpid */
    "    svc #0\n"
    "    ret\n"
    ".globl guest_getuid\n"
    ".type guest_getuid,@function\n"
    "guest_getuid:\n"
    "    mov x8, #174\n"         /* __NR_getuid */
    "    svc #0\n"
    "    ret\n"
    ".globl guest_unused\n"
    ".type guest_unused,@function\n"
    "guest_unused:\n"
    "    mov x8, #1000\n"        /* not an allocated syscall: host must say -ENOSYS */
    "    svc #0\n"
    "    ret\n"
    ".globl __guest_end\n"
    "__guest_end:\n"
    ".popsection\n"
);

extern long guest_write(long fd, const void *buf, long len);
extern long guest_getpid(void);
extern long guest_getuid(void);
extern long guest_unused(void);
extern char __guest_start[];
extern char __guest_end[];

static volatile long g_traps;          /* total SIGSYS traps taken */
static volatile long g_traps_bad_ip;   /* traps whose si_call_addr was outside guest code */
static volatile long g_traps_bad_code; /* traps whose si_code was not SYS_SECCOMP */

static int is_guest_ip(uintptr_t ip)
{
    return ip >= (uintptr_t)__guest_start && ip < (uintptr_t)__guest_end;
}

/*
 * The SIGSYS handler plays the part ohshim's personality core will play: look at the
 * trapped system call (number in x8, arguments in x0..x5), decide, run the allowed call
 * from here (this code is outside the guest range, so the filter lets it through), and
 * put the result where the guest expects it (x0 in the saved context).
 */
static void on_sigsys(int sig, siginfo_t *info, void *vctx)
{
    ucontext_t *uc = (ucontext_t *)vctx;
    unsigned long long *regs = uc->uc_mcontext.regs; /* __u64[31]: x0..x30 */
    long nr = (long)regs[8];
    long ret;

    (void)sig;
    g_traps++;
    if (info->si_code != SYS_SECCOMP) {
        g_traps_bad_code++;
    }
    if (!is_guest_ip((uintptr_t)info->si_call_addr)) {
        g_traps_bad_ip++;
    }

    switch (nr) {
    case SYS_write:
        ret = syscall(SYS_write, (int)regs[0], (const void *)(uintptr_t)regs[1], (size_t)regs[2]);
        break;
    case SYS_getpid:
        ret = syscall(SYS_getpid);
        break;
    case SYS_getuid:
        ret = syscall(SYS_getuid);
        break;
    default:
        /* Nothing emulates this one (yet): answer as a kernel that does not know it. */
        ret = -ENOSYS;
        break;
    }
    regs[0] = (uint64_t)ret; /* the guest reads its result from x0 */
}

static int install_gate(void)
{
    uint32_t lo = (uint32_t)(uintptr_t)__guest_start;
    uint32_t hi = (uint32_t)(uintptr_t)__guest_end;

    /*
     * if (ip >= lo && ip < hi) -> TRAP, else ALLOW.
     * BPF_LD|BPF_W loads the low 32 bits of instruction_pointer; user-space code
     * addresses fit in 32 bits on arm64 Android.
     */
    struct sock_filter filter[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, (uint32_t)offsetof(struct seccomp_data, instruction_pointer)),
        BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, lo, 0, 2), /* ip < lo  -> skip the next two, ALLOW */
        BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, hi, 1, 0), /* ip >= hi -> skip one, ALLOW */
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog prog = {
        .len = (unsigned short)(sizeof(filter) / sizeof(filter[0])),
        .filter = filter,
    };

    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) {
        perror("ohgate: prctl(PR_SET_NO_NEW_PRIVS)");
        return -1;
    }
    if (syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, SECCOMP_FILTER_FLAG_TSYNC, &prog) != 0) {
        fprintf(stderr, "ohgate: seccomp(SET_MODE_FILTER, TSYNC): %s\n", strerror(errno));
        return -1;
    }
    return 0;
}

int main(void)
{
    struct sigaction sa;
    struct sigaction old;
    long page = sysconf(_SC_PAGESIZE);
    char *buf;
    long host_pid = getpid();
    long host_uid = getuid();
    long traps_before, guest_pid, untrapped_pid, guest_uid, unused_ret, written;
    int ok = 1;
    const char msg[] = "ohgate: hello from guest code, through the seccomp gate\n";

    setvbuf(stdout, NULL, _IONBF, 0); /* each line is one write, even if something traps */

    buf = mmap(NULL, (size_t)page, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (buf == MAP_FAILED) {
        perror("ohgate: mmap");
        return 2;
    }
    snprintf(buf, (size_t)page, "ohgate: probe running (pid %ld, uid %ld, page %ld)", host_pid, host_uid, page);

    printf("ohgate: guest code   [%p, %p)  %ld bytes\n",
           (void *)__guest_start, (void *)__guest_end,
           (long)(__guest_end - __guest_start));
    printf("ohgate: %s\n", buf);

    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = on_sigsys;
    sa.sa_flags = SA_SIGINFO;
    sigemptyset(&sa.sa_mask);
    if (sigaction(SIGSYS, &sa, &old) != 0) {
        perror("ohgate: sigaction(SIGSYS)");
        return 2;
    }

    if (install_gate() != 0) {
        return 2; /* the sandbox refused the gate: that is a finding, not a crash */
    }
    printf("ohgate: seccomp gate installed over the guest range\n");

    /* 1. Guest write: the handler forwards it, the text arrives. */
    written = guest_write(1, msg, (long)(sizeof(msg) - 1));
    if (written != (long)(sizeof(msg) - 1)) {
        printf("ohgate: FAIL guest write returned %ld (expected %ld)\n", written, (long)(sizeof(msg) - 1));
        ok = 0;
    }

    /* 2. Guest getpid: must be trapped, forwarded, and equal to the host's pid. */
    traps_before = g_traps;
    guest_pid = guest_getpid();
    if (g_traps != traps_before + 1) {
        printf("ohgate: FAIL guest getpid was not trapped (traps %ld -> %ld)\n", traps_before, g_traps);
        ok = 0;
    }
    if (guest_pid != host_pid) {
        printf("ohgate: FAIL guest getpid = %ld, host getpid = %ld\n", guest_pid, host_pid);
        ok = 0;
    } else {
        printf("ohgate: guest getpid = %ld, host getpid = %ld (match)\n", guest_pid, host_pid);
    }

    /* 3. The same call from the shim's own code must NOT be trapped. */
    traps_before = g_traps;
    untrapped_pid = getpid();
    if (g_traps != traps_before || untrapped_pid != host_pid) {
        printf("ohgate: FAIL host getpid was trapped or disagreed (traps %ld -> %ld, pid %ld)\n",
               traps_before, g_traps, untrapped_pid);
        ok = 0;
    }

    /* 4. Guest getuid: second forwarded call, different number. */
    guest_uid = guest_getuid();
    if (guest_uid != host_uid) {
        printf("ohgate: FAIL guest getuid = %ld, host getuid = %ld\n", guest_uid, host_uid);
        ok = 0;
    }

    /* 5. A number nothing implements: the handler answers -ENOSYS like a real kernel would. */
    unused_ret = guest_unused();
    if (unused_ret != -ENOSYS) {
        printf("ohgate: FAIL unused syscall returned %ld (expected %ld)\n", unused_ret, (long)-ENOSYS);
        ok = 0;
    }

    if (g_traps_bad_code != 0) {
        printf("ohgate: FAIL %ld traps without si_code == SYS_SECCOMP\n", g_traps_bad_code);
        ok = 0;
    }
    if (g_traps_bad_ip != 0) {
        printf("ohgate: FAIL %ld traps from outside the guest range\n", g_traps_bad_ip);
        ok = 0;
    }
    if (g_traps != EXPECTED_TRAPS) {
        printf("ohgate: FAIL took %ld traps in total (expected %d)\n", g_traps, EXPECTED_TRAPS);
        ok = 0;
    }

    printf("ohgate: traps=%ld (write, getpid, getuid, unused; host getpid untrapped)\n", g_traps);
    printf(ok ? "ohgate: ALL OK\n" : "ohgate: FAILED\n");
    return ok ? 0 : 1;
}