/*
 * ohshim - M1 prototype for Amity's native route (docs/NATIVE-RUNTIME.md).
 *
 * Runs ONE unmodified OpenHarmony musl program from the pinned image inside the
 * Amity app sandbox, with no VM and no CPU emulation:
 *
 *   - maps the guest ELF (and its musl interpreter /lib/ld-musl-aarch64.so.1) itself,
 *   - installs a SECCOMP_RET_TRAP filter that traps EVERY syscall whose instruction
 *     pointer is not inside this shim's own executable mapping or the kernel vDSO,
 *   - answers each trapped syscall from the SIGSYS handler: re-issues it from the
 *     shim's code with raw `svc #0` (outside the filter only by IP), rewriting
 *     absolute guest paths into the guest root directory,
 *   - builds the initial stack (argc/argv/envp/auxv) and jumps into the guest's
 *     entry point.
 *
 * Usage: ohshim <guest-root> <guest-program> [args...]
 * Environment: OHSHIM_VERBOSE=1 prints loader chatter on stderr.
 *
 * This is research code: it runs a guest program, not OpenHarmony's system services.
 */
#define _GNU_SOURCE
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <link.h>
#include <signal.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <ucontext.h>
#include <unistd.h>

#ifndef SECCOMP_FILTER_FLAG_TSYNC
#define SECCOMP_FILTER_FLAG_TSYNC 1
#endif

#define GUEST_PAGE 4096L
#define GUEST_STACK_SIZE (1024 * 1024)
#define PATHBUF 2048

static const char *g_root;      /* guest root, absolute host path, no trailing slash */
static size_t g_root_len;
static int g_verbose;
static volatile long g_syscalls;   /* trapped syscalls forwarded so far */
static volatile long g_paths;      /* how many of those had a rewritten path */
static volatile long g_bad;        /* traps from outside guest code that we did not expect */
static volatile long g_traced;     /* trapped syscalls logged so far (verbose, capped) */
static const char *g_prog_guest;   /* guest path of the running program, e.g. /system/bin/sh */
static char g_prog_host[PATHBUF];  /* host path of that program inside the guest root */
static unsigned long g_host_tp;    /* the shim's own thread pointer (bionic TLS), read at startup */

static inline unsigned long read_tpidr_el0(void)
{
    unsigned long v;
    __asm__ volatile("mrs %0, tpidr_el0" : "=r"(v));
    return v;
}

static inline void write_tpidr_el0(unsigned long v)
{
    __asm__ volatile("msr tpidr_el0, %0" ::"r"(v) : "memory");
}

static void vlog(const char *fmt, ...) __attribute__((no_stack_protector));
static void vlog(const char *fmt, ...)
{
    if (!g_verbose) return;
    char buf[512];
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    if (n > 0) {
        if (n > (int)sizeof(buf)) n = (int)sizeof(buf);
        long r = syscall(SYS_write, 2, buf, (size_t)n);
        (void)r;
    }
}

/* ---- raw syscall (always executed from this file's text, inside the allowed range) ---- */

static long raw_syscall6(long nr, long a0, long a1, long a2, long a3, long a4, long a5)
{
    register long x8 __asm__("x8") = nr;
    register long x0 __asm__("x0") = a0;
    register long x1 __asm__("x1") = a1;
    register long x2 __asm__("x2") = a2;
    register long x3 __asm__("x3") = a3;
    register long x4 __asm__("x4") = a4;
    register long x5 __asm__("x5") = a5;
    __asm__ volatile("svc #0"
                     : "+r"(x0)
                     : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5)
                     : "memory");
    return x0;
}

/* ---- path rewriting: guest absolute paths -> <root>/... ---- */

/* Returns 1 if the guest path must be passed to the host unchanged. */
static int passthrough_path(const char *p)
{
    static const char *const keep[] = {
        "/proc/", "/sys/", "/dev/null", "/dev/zero", "/dev/urandom", "/dev/random",
        "/dev/tty", "/dev/ptmx", "/dev/full", "/dev/stdin", "/dev/stdout", "/dev/stderr",
        NULL
    };
    for (int i = 0; keep[i]; i++) {
        size_t n = strlen(keep[i]);
        if (strncmp(p, keep[i], n) == 0) return 1;
    }
    return 0;
}

/*
 * Rewrites absolute guest paths into the guest root, lexically collapsing "." and ".."
 * so a guest cannot climb out of its root. Relative paths are left alone (the shim's
 * working directory is the guest root). Returns the rewritten string in out, or NULL
 * when the path should be used as-is.
 */
static char *rewrite_path(const char *in, char *out, size_t outsz)
{
    if (in == NULL || in[0] != '/') return NULL;
    if (passthrough_path(in)) return NULL;

    size_t o = 0;
    if (g_root_len + 1 >= outsz) return NULL;
    memcpy(out, g_root, g_root_len);
    o = g_root_len;

    const char *p = in;
    while (*p) {
        while (*p == '/') p++;
        if (!*p) break;
        const char *seg = p;
        while (*p && *p != '/') p++;
        size_t len = (size_t)(p - seg);
        if (len == 1 && seg[0] == '.') continue;
        if (len == 2 && seg[0] == '.' && seg[1] == '.') {
            /* pop one component, never past the root */
            while (o > g_root_len && out[o - 1] != '/') o--;
            if (o > g_root_len) o--; /* drop the slash */
            continue;
        }
        if (o + 1 + len >= outsz) return NULL;
        out[o++] = '/';
        memcpy(out + o, seg, len);
        o += len;
    }
    if (o == 0) out[o++] = '/';
    out[o] = 0;
    return out;
}

/* ---- syscall argument helpers (args are in the trapped register set) ---- */

static int is_path_syscall(long nr)
{
    switch (nr) {
    case SYS_openat:
    case SYS_openat2:
    case SYS_newfstatat:
    case SYS_statx:
    case SYS_readlinkat:
    case SYS_faccessat:
    case SYS_faccessat2:
    case SYS_execve:
    case SYS_execveat:
    case SYS_chdir:
    case SYS_mkdirat:
    case SYS_unlinkat:
    case SYS_fchmodat:
    case SYS_fchownat:
    case SYS_utimensat:
    case SYS_mknodat:
    case SYS_statfs:
    case SYS_truncate:
        return 1;
    default:
        return 0;
    }
}

/* Which argument index holds the path for each syscall we rewrite. */
static int path_arg_index(long nr)
{
    switch (nr) {
    case SYS_openat: case SYS_openat2: case SYS_newfstatat: case SYS_statx:
    case SYS_readlinkat: case SYS_faccessat: case SYS_faccessat2:
    case SYS_execveat: case SYS_mkdirat: case SYS_unlinkat: case SYS_fchmodat:
    case SYS_fchownat: case SYS_utimensat: case SYS_mknodat:
        return 1;
    default:
        return 0; /* execve, chdir, statfs, truncate */
    }
}

/* ---- SIGSYS: the whole of "ikernel" for M1 ---- */

static void handle_sigsys(siginfo_t *info, ucontext_t *uc) __attribute__((no_stack_protector));
static void handle_sigsys(siginfo_t *info, ucontext_t *uc)
{
    unsigned long long *regs = uc->uc_mcontext.regs; /* x0..x30 */
    long nr = (long)regs[8];
    long a[6];
    for (int i = 0; i < 6; i++) a[i] = (long)regs[i];

    if (info->si_code != SYS_SECCOMP) {
        g_bad++;
        regs[0] = (unsigned long long)-ENOSYS;
        return;
    }

    /* Verbose diagnostics: name the first few trapped syscalls and what they returned.
       "host rejected syscall N" style logging (docs/NATIVE-RUNTIME.md 6.1). */
    long trace = 0;
    if (g_verbose && g_traced < 250) trace = ++g_traced;

    /* The guest must see itself, not libohshim.so, through /proc/self/exe: ling and
       mksh both look at their own path. readlinkat gets the guest path; openat gets the file. */
    if (nr == SYS_readlinkat && g_prog_guest != NULL) {
        const char *p = (const char *)(uintptr_t)a[1];
        if (p != NULL && strcmp(p, "/proc/self/exe") == 0) {
            char *buf = (char *)(uintptr_t)a[2];
            size_t bsz = (size_t)a[3];
            size_t n = strlen(g_prog_guest);
            if (buf != NULL && bsz > 0) {
                if (n > bsz) n = bsz;
                memcpy(buf, g_prog_guest, n);
            }
            g_syscalls++;
            regs[0] = (unsigned long long)n;
            if (trace) vlog("ohshim: trap %ld syscall readlinkat(/proc/self/exe) -> %ld\n", trace, (long)n);
            return;
        }
    }
    if ((nr == SYS_openat || nr == SYS_openat2) && g_prog_guest != NULL) {
        const char *p = (const char *)(uintptr_t)a[1];
        if (p != NULL && strcmp(p, "/proc/self/exe") == 0) {
            a[1] = (long)(uintptr_t)g_prog_host;
            g_syscalls++;
            long oret = raw_syscall6(nr, a[0], a[1], a[2], a[3], a[4], a[5]);
            regs[0] = (unsigned long long)oret;
            if (trace) vlog("ohshim: trap %ld syscall openat(/proc/self/exe) -> %ld\n", trace, oret);
            return;
        }
    }

    char pbuf[PATHBUF];
    if (is_path_syscall(nr)) {
        int ai = path_arg_index(nr);
        const char *guest = (const char *)(uintptr_t)a[ai];
        if (guest != NULL) {
            char *rw = rewrite_path(guest, pbuf, sizeof(pbuf));
            if (rw != NULL) {
                a[ai] = (long)(uintptr_t)rw;
                /* keep a copy of the original for logging before it is overwritten */
                g_paths++;
                vlog("ohshim: %s %s -> %s\n", nr == SYS_openat ? "openat" : "path",
                     guest, rw);
            }
        }
    }

    g_syscalls++;
    long ret = raw_syscall6(nr, a[0], a[1], a[2], a[3], a[4], a[5]);
    regs[0] = (unsigned long long)ret;
    if (trace) {
        /* A syscall the *host* refused (as opposed to one the guest should not have made)
           shows up here as an errno the guest did not expect. */
        vlog("ohshim: trap %ld syscall %ld(x0=%ld) -> %ld%s\n", trace, nr, a[0], ret,
             ret == -ENOSYS ? "  (host: no such syscall)" : "");
    }
}

/*
 * The OpenHarmony musl loader does not wait for its first syscall to take over the thread
 * pointer: __dls2b calls __init_tp, which writes TPIDR_EL0 with musl's own TLS block. Every
 * trapped syscall after that is handled here with TPIDR_EL0 pointing at musl's TLS, while
 * the bionic libc functions this handler uses (vsnprintf, syscall/errno, ...) read bionic's
 * thread pointer from TPIDR_EL0 and dereference it. In alpha.8 the very first verbose line
 * crashed in vsnprintf that way (exit 139, SIGSEGV, no trap line in the log).
 * So: swap in the shim's own thread pointer for the duration of the handler, and hand the
 * guest's value back untouched before returning to it.
 */
static void on_sigsys(int sig, siginfo_t *info, void *vctx) __attribute__((no_stack_protector));
static void on_sigsys(int sig, siginfo_t *info, void *vctx)
{
    (void)sig;
    unsigned long guest_tp = read_tpidr_el0();
    if (g_host_tp != 0) write_tpidr_el0(g_host_tp);
    handle_sigsys(info, (ucontext_t *)vctx);
    write_tpidr_el0(guest_tp);
}

/*
 * Program header copy of the filter below, with [lo,hi) allowed twice: once for the shim's
 * own text and once for the kernel vDSO. The vDSO range is essential, not an optimisation:
 * on arm64 the kernel does not take a restorer from sigaction; it sets the signal handler's
 * return address (x30) to __kernel_rt_sigreturn inside the vDSO, which runs
 * `mov x8, #__NR_rt_sigreturn; svc #0`. With the alpha.5 filter that svc was trapped like a
 * guest syscall, while SIGSYS was still blocked for the handler, so seccomp killed the process
 * with SIGSYS (exit 159) the first time any guest syscall returned. ohgate never hit this
 * because its filter traps only a narrow range and allows everything else.
 *
 *   ip = instruction_pointer
 *   if hi32(ip)==hi32(shim) and lo32(shim)<=lo32(ip)<hi32word(shim) -> ALLOW
 *   if hi32(ip)==hi32(vdso) and lo32(vdso)<=lo32(ip)<hi32word(vdso) -> ALLOW
 *   otherwise -> TRAP
 */
static int install_gate(uintptr_t lo, uintptr_t hi, uintptr_t vlo, uintptr_t vhi)
{
    uint32_t lo_lo = (uint32_t)lo, hi_lo = (uint32_t)hi;
    uint32_t lo_hi = (uint32_t)(lo >> 32), hi_hi = (uint32_t)(hi >> 32);
    uint32_t vlo_lo = (uint32_t)vlo, vhi_lo = (uint32_t)vhi;
    uint32_t vlo_hi = (uint32_t)(vlo >> 32), vhi_hi = (uint32_t)(vhi >> 32);
    if (lo_hi != hi_hi) {
        fprintf(stderr, "ohshim: shim mapping crosses a 4 GiB boundary (%#lx..%#lx); unsupported\n",
                (unsigned long)lo, (unsigned long)hi);
        return -1;
    }
    if (vhi_hi != vlo_hi) vhi_lo = 0xffffffffu; /* vDSO crosses 4 GiB: allow to the end of its word */
    struct sock_filter filter[] = {
        /* shim range */
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, (uint32_t)offsetof(struct seccomp_data, instruction_pointer) + 4),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, hi_hi, 0, 4),      /* 1: hi differs -> vDSO check (6) */
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, (uint32_t)offsetof(struct seccomp_data, instruction_pointer)),
        BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, lo_lo, 0, 8),      /* 3: ip < lo  -> TRAP (12) */
        BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, hi_lo, 7, 0),      /* 4: ip >= hi -> TRAP (12) */
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),          /* 5: shim */
        /* vDSO range */
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, (uint32_t)offsetof(struct seccomp_data, instruction_pointer) + 4),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, vlo_hi, 0, 4),     /* 7: hi differs -> TRAP (12) */
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, (uint32_t)offsetof(struct seccomp_data, instruction_pointer)),
        BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, vlo_lo, 0, 2),     /* 9: ip < vdso lo -> TRAP (12) */
        BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, vhi_lo, 1, 0),     /* 10: ip >= vdso hi -> TRAP (12) */
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),          /* 11: vDSO */
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP),           /* 12 */
    };
    struct sock_fprog prog = {
        .len = (unsigned short)(sizeof(filter) / sizeof(filter[0])),
        .filter = filter,
    };
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) {
        perror("ohshim: prctl(PR_SET_NO_NEW_PRIVS)");
        return -1;
    }
    if (syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, SECCOMP_FILTER_FLAG_TSYNC, &prog) != 0) {
        perror("ohshim: seccomp(SET_MODE_FILTER, TSYNC)");
        return -1;
    }
    return 0;
}

/* ---- our own mapped range, from the auxv the kernel handed to this static PIE ---- */

static uintptr_t g_self_lo, g_self_hi;

/*
 * Looks at our own program headers (AT_PHDR/AT_PHNUM/AT_PHENT) and returns the
 * smallest..largest address covered by our PT_LOAD segments. Every syscall issued from
 * this range is the shim (or its static libc); everything else is guest code.
 */
static int find_own_range(void)
{
    uintptr_t phdr = (uintptr_t)getauxval(AT_PHDR);
    unsigned long phent = getauxval(AT_PHENT);
    unsigned long phnum = getauxval(AT_PHNUM);
    if (phdr == 0 || phent != sizeof(Elf64_Phdr) || phnum == 0 || phnum > 256) return -1;
    const Elf64_Phdr *ph = (const Elf64_Phdr *)phdr;
    uintptr_t base = 0;
    int have_base = 0;
    for (unsigned long i = 0; i < phnum; i++) {
        if (ph[i].p_type == PT_PHDR) { base = phdr - ph[i].p_vaddr; have_base = 1; break; }
    }
    if (!have_base) {
        /* Without PT_PHDR the kernel reports AT_PHDR as base + e_phoff. */
        for (unsigned long i = 0; i < phnum; i++) {
            if (ph[i].p_type == PT_LOAD && ph[i].p_offset == 0) {
                base = phdr - ph[i].p_vaddr - ph[i].p_offset;
                break;
            }
        }
    }
    uintptr_t lo = (uintptr_t)-1, hi = 0;
    for (unsigned long i = 0; i < phnum; i++) {
        if (ph[i].p_type != PT_LOAD) continue;
        uintptr_t s = base + ph[i].p_vaddr;
        uintptr_t e = s + ph[i].p_memsz;
        if (s < lo) lo = s;
        if (e > hi) hi = e;
    }
    if (hi <= lo) return -1;
    g_self_lo = lo;
    g_self_hi = hi;
    return 0;
}

static uintptr_t g_vdso_lo, g_vdso_hi;

/*
 * The kernel vDSO range, from AT_SYSINFO_EHDR and the ELF program headers mapped there.
 * It holds the signal-return trampoline (see install_gate), so the gate must let it through.
 */
static int find_vdso_range(void)
{
    uintptr_t base = (uintptr_t)getauxval(AT_SYSINFO_EHDR);
    if (base == 0) return -1;
    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)base;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 || eh->e_ident[EI_CLASS] != ELFCLASS64) return -1;
    if (eh->e_phoff + (uint64_t)eh->e_phnum * eh->e_phentsize > 65536) return -1;
    const Elf64_Phdr *ph = (const Elf64_Phdr *)(base + eh->e_phoff);
    uintptr_t hi = 0;
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type != PT_LOAD) continue;
        uintptr_t e = base + (uintptr_t)ph[i].p_vaddr + (uintptr_t)ph[i].p_memsz;
        if (e > hi) hi = e;
    }
    if (hi <= base) return -1;
    g_vdso_lo = base;
    g_vdso_hi = hi;
    return 0;
}

/* ---- ELF loading ---- */

static unsigned char *read_whole_file(const char *path, size_t *out_size)
{
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return NULL;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) { close(fd); return NULL; }
    size_t sz = (size_t)st.st_size;
    unsigned char *buf = malloc(sz);
    if (!buf) { close(fd); return NULL; }
    size_t got = 0;
    while (got < sz) {
        ssize_t n = read(fd, buf + got, sz - got);
        if (n <= 0) break;
        got += (size_t)n;
    }
    close(fd);
    if (got != sz) { free(buf); return NULL; }
    *out_size = sz;
    return buf;
}

struct image {
    uintptr_t base;        /* load bias: runtime address = base + p_vaddr */
    uintptr_t entry;       /* runtime entry point */
    uintptr_t phdr;        /* runtime address of the program header table */
    unsigned phent, phnum;
    uintptr_t lo, hi;      /* mapped range */
};

static int load_elf(const unsigned char *data, size_t size, const char *what, struct image *out)
{
    if (size < sizeof(Elf64_Ehdr)) { fprintf(stderr, "ohshim: %s: too small\n", what); return -1; }
    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)data;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 || eh->e_ident[EI_CLASS] != ELFCLASS64) {
        fprintf(stderr, "ohshim: %s: not an ELF64 file\n", what); return -1;
    }
    if (eh->e_machine != EM_AARCH64) { fprintf(stderr, "ohshim: %s: not aarch64\n", what); return -1; }
    if (eh->e_type != ET_DYN) { fprintf(stderr, "ohshim: %s: only PIE (ET_DYN) images are supported\n", what); return -1; }
    if (eh->e_phoff + (uint64_t)eh->e_phnum * eh->e_phentsize > size) { fprintf(stderr, "ohshim: %s: bad phdrs\n", what); return -1; }

    const Elf64_Phdr *ph = (const Elf64_Phdr *)(data + eh->e_phoff);
    uintptr_t min_v = (uintptr_t)-1, max_v = 0;
    uintptr_t phdr_vaddr = 0;
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_LOAD) {
            uintptr_t s = ph[i].p_vaddr & ~(GUEST_PAGE - 1);
            uintptr_t e = (ph[i].p_vaddr + ph[i].p_memsz + GUEST_PAGE - 1) & ~(GUEST_PAGE - 1);
            if (s < min_v) min_v = s;
            if (e > max_v) max_v = e;
        } else if (ph[i].p_type == PT_PHDR) {
            phdr_vaddr = ph[i].p_vaddr;
        }
    }
    if (max_v == 0 || min_v == (uintptr_t)-1) { fprintf(stderr, "ohshim: %s: no PT_LOAD\n", what); return -1; }
    size_t span = (size_t)(max_v - min_v);
    /*
     * Map the whole span read-write (anonymous memory comes zero-filled, so .bss needs no
     * work), copy every segment's file bytes into it, and only then tighten each segment's
     * page protections with mprotect. Copying into a segment that was already made read-only
     * or executable faults — that bug made 0.2.0-alpha.4's shim die with SIGSEGV (139) before
     * it printed anything.
     */
    void *res = mmap(NULL, span, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    if (res == MAP_FAILED) { perror("ohshim: mmap guest image"); return -1; }
    uintptr_t bias = (uintptr_t)res - min_v;

    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type != PT_LOAD || ph[i].p_filesz == 0) continue;
        if (ph[i].p_offset + ph[i].p_filesz > size) {
            fprintf(stderr, "ohshim: %s: truncated segment %d (offset %#lx + %#lx > %zu)\n",
                    what, i, (unsigned long)ph[i].p_offset, (unsigned long)ph[i].p_filesz, size);
            return -1;
        }
        if (ph[i].p_memsz < ph[i].p_filesz) {
            fprintf(stderr, "ohshim: %s: segment %d has filesz > memsz\n", what, i);
            return -1;
        }
        memcpy((void *)(bias + ph[i].p_vaddr), data + ph[i].p_offset, ph[i].p_filesz);
    }
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type != PT_LOAD || ph[i].p_memsz == 0) continue;
        uintptr_t page = (bias + ph[i].p_vaddr) & ~(GUEST_PAGE - 1);
        size_t delta = (size_t)((bias + ph[i].p_vaddr) - page);
        size_t map_len = (size_t)(ph[i].p_memsz + delta + GUEST_PAGE - 1) & ~(size_t)(GUEST_PAGE - 1);
        int prot = PROT_READ;
        if (ph[i].p_flags & PF_W) prot |= PROT_WRITE;
        if (ph[i].p_flags & PF_X) prot |= PROT_EXEC;
        if (mprotect((void *)page, map_len, prot) != 0) {
            perror("ohshim: mprotect guest segment");
            return -1;
        }
    }
    out->base = bias;
    out->entry = bias + eh->e_entry;
    out->phdr = bias + (phdr_vaddr ? phdr_vaddr : eh->e_phoff);
    out->phent = eh->e_phentsize;
    out->phnum = eh->e_phnum;
    out->lo = bias + min_v;
    out->hi = bias + max_v;
    return 0;
}

static int find_interp(const unsigned char *data, size_t size, char *out, size_t outsz)
{
    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)data;
    const Elf64_Phdr *ph = (const Elf64_Phdr *)(data + eh->e_phoff);
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_INTERP && ph[i].p_filesz > 0 && ph[i].p_filesz < outsz
            && ph[i].p_offset + ph[i].p_filesz <= size) {
            memcpy(out, data + ph[i].p_offset, ph[i].p_filesz);
            out[ph[i].p_filesz] = 0;
            return 0;
        }
    }
    return -1;
}

static char *host_path_for(const char *guest_path, char *out, size_t outsz)
{
    if (rewrite_path(guest_path, out, outsz) == NULL) {
        snprintf(out, outsz, "%s", guest_path);
    }
    return out;
}

/* ---- initial guest stack: argc, argv, envp, auxv ---- */

static void put_aux(unsigned long long *aux, int *n, unsigned long long type, unsigned long long val)
{
    aux[(*n)++] = type;
    aux[(*n)++] = val;
}

static uintptr_t build_stack(const struct image *prog, const struct image *interp,
                             uintptr_t interp_base, int argc, char **argv)
{
    static const char *env[] = {
        "PATH=/system/bin:/system/sbin",
        "LD_LIBRARY_PATH=/system/lib64:/system/lib:/lib64:/lib:/usr/local/lib:/usr/lib",
        "HOME=/",
        "TERM=dumb",
        "TMPDIR=/tmp",
        NULL
    };
    char *stack = mmap(NULL, GUEST_STACK_SIZE, PROT_READ | PROT_WRITE,
                       MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (stack == MAP_FAILED) { perror("ohshim: mmap stack"); exit(1); }
    uintptr_t top = (uintptr_t)stack + GUEST_STACK_SIZE;
    uintptr_t sp = top;

    size_t nenv = 0;
    while (env[nenv]) nenv++;

    /* strings: argv[0..argc-1], env */
    uintptr_t *argv_ptrs = calloc((size_t)argc + 1, sizeof(uintptr_t));
    uintptr_t *env_ptrs = calloc(nenv + 1, sizeof(uintptr_t));
    for (int i = argc - 1; i >= 0; i--) {
        size_t l = strlen(argv[i]) + 1;
        sp -= l;
        memcpy((void *)sp, argv[i], l);
        argv_ptrs[i] = sp;
    }
    for (size_t i = nenv; i-- > 0;) {
        size_t l = strlen(env[i]) + 1;
        sp -= l;
        memcpy((void *)sp, env[i], l);
        env_ptrs[i] = sp;
    }
    sp -= 16;                 /* AT_RANDOM */
    uintptr_t random = sp;
    for (int i = 0; i < 16; i++) ((unsigned char *)random)[i] = (unsigned char)(0x5a ^ (i * 37) ^ (uintptr_t)stack);
    size_t execfn_len = strlen(argv[0]) + 1;
    sp -= execfn_len;
    memcpy((void *)sp, argv[0], execfn_len);
    uintptr_t execfn = sp;
    /* "aarch64" platform string for AT_PLATFORM */
    sp -= 8;
    memcpy((void *)sp, "aarch64", 8);
    uintptr_t platform = sp;

    sp &= ~(uintptr_t)15;

    /* word count: argc + argv + NULL + env + NULL + auxv pairs + AT_NULL */
    int auxn = 0;
    unsigned long long aux[40];
    put_aux(aux, &auxn, AT_PHDR, prog->phdr);
    put_aux(aux, &auxn, AT_PHENT, prog->phent);
    put_aux(aux, &auxn, AT_PHNUM, prog->phnum);
    put_aux(aux, &auxn, AT_PAGESZ, GUEST_PAGE);
    put_aux(aux, &auxn, AT_BASE, interp_base);
    put_aux(aux, &auxn, AT_FLAGS, 0);
    put_aux(aux, &auxn, AT_ENTRY, prog->entry);
    put_aux(aux, &auxn, AT_UID, (unsigned long long)getuid());
    put_aux(aux, &auxn, AT_EUID, (unsigned long long)geteuid());
    put_aux(aux, &auxn, AT_GID, (unsigned long long)getgid());
    put_aux(aux, &auxn, AT_EGID, (unsigned long long)getegid());
    put_aux(aux, &auxn, AT_SECURE, 0);
    put_aux(aux, &auxn, AT_RANDOM, random);
    put_aux(aux, &auxn, AT_HWCAP, (unsigned long long)getauxval(AT_HWCAP));
    put_aux(aux, &auxn, AT_HWCAP2, (unsigned long long)getauxval(AT_HWCAP2));
    put_aux(aux, &auxn, AT_PLATFORM, platform);
    put_aux(aux, &auxn, AT_CLKTCK, 100);
    put_aux(aux, &auxn, AT_EXECFN, execfn);
    put_aux(aux, &auxn, AT_NULL, 0);
    (void)interp;

    /* total words: 1 (argc) + argc + 1 + nenv + 1 + auxn */
    size_t words = 1 + (size_t)argc + 1 + nenv + 1 + (size_t)auxn;
    sp -= words * 8;
    sp &= ~(uintptr_t)15;
    unsigned long long *w = (unsigned long long *)sp;
    size_t k = 0;
    w[k++] = (unsigned long long)argc;
    for (int i = 0; i < argc; i++) w[k++] = argv_ptrs[i];
    w[k++] = 0;
    for (size_t i = 0; i < nenv; i++) w[k++] = env_ptrs[i];
    w[k++] = 0;
    for (int i = 0; i < auxn; i++) w[k++] = aux[i];
    return sp;
}

void enter_guest(uintptr_t entry, uintptr_t sp) __attribute__((noreturn));
__asm__(
    ".pushsection .text.enter_guest,\"ax\",@progbits\n"
    ".globl enter_guest\n"
    ".type enter_guest,@function\n"
    "enter_guest:\n"
    "    mov sp, x1\n"
    "    mov x29, #0\n"
    "    mov x30, #0\n"
    "    br x0\n"
    ".size enter_guest, .-enter_guest\n"
    ".popsection\n"
);

int main(int argc, char **argv)
{
    /*
     * stdout is a pipe here, so bionic would fully buffer it and a crash would swallow every
     * line printed so far (exactly what the first phone run showed: exit 139, no output).
     * Unbuffered output means a crash still leaves its trail in the troubleshooting log.
     */
    setvbuf(stdout, NULL, _IONBF, 0);
    if (argc < 3) {
        fprintf(stderr, "usage: ohshim <guest-root> <guest-program> [args...]\n");
        return 2;
    }
    g_verbose = getenv("OHSHIM_VERBOSE") != NULL;
    g_root = argv[1];
    g_root_len = strlen(g_root);
    while (g_root_len > 1 && g_root[g_root_len - 1] == '/') g_root_len--;

    /* Make sure the first three fds are open so the guest's 0/1/2 behave. */
    for (int fd = 0; fd < 3; fd++) {
        if (fcntl(fd, F_GETFD) < 0) {
            int nfd = open("/dev/null", O_RDWR);
            if (nfd >= 0 && nfd != fd) { dup2(nfd, fd); if (nfd > 2) close(nfd); }
        }
    }

    g_prog_guest = argv[2];
    host_path_for(argv[2], g_prog_host, sizeof(g_prog_host));
    size_t prog_size = 0;
    unsigned char *prog_data = read_whole_file(g_prog_host, &prog_size);
    if (!prog_data) {
        fprintf(stderr, "ohshim: cannot read guest program %s (%s): %s\n", argv[2], g_prog_host, strerror(errno));
        return 3;
    }
    printf("ohshim: guest root   %s\n", g_root);
    printf("ohshim: guest program %s (%zu bytes)\n", argv[2], prog_size);

    struct image prog, interp;
    if (load_elf(prog_data, prog_size, argv[2], &prog) != 0) return 3;
    printf("ohshim: program mapped at %#lx, entry %#lx\n", (unsigned long)prog.base, (unsigned long)prog.entry);

    char interp_path[256];
    uintptr_t entry;
    uintptr_t interp_base = 0;
    if (find_interp(prog_data, prog_size, interp_path, sizeof(interp_path)) == 0) {
        char interp_host[PATHBUF];
        host_path_for(interp_path, interp_host, sizeof(interp_host));
        size_t interp_size = 0;
        unsigned char *interp_data = read_whole_file(interp_host, &interp_size);
        if (!interp_data) {
            fprintf(stderr, "ohshim: cannot read interpreter %s (%s): %s\n", interp_path, interp_host, strerror(errno));
            return 3;
        }
        if (load_elf(interp_data, interp_size, interp_path, &interp) != 0) return 3;
        interp_base = interp.base;
        entry = interp.entry;
        printf("ohshim: interpreter  %s (%zu bytes) mapped at %#lx\n", interp_path, interp_size, (unsigned long)interp.base);
        free(interp_data);
    } else {
        entry = prog.entry;
        printf("ohshim: static program, no interpreter\n");
    }

    /* Guest argv: program path as argv[0], then the remaining arguments. */
    int g_argc = argc - 2;
    char **g_argv = calloc((size_t)g_argc + 1, sizeof(char *));
    g_argv[0] = argv[2];
    for (int i = 1; i < g_argc; i++) g_argv[i] = argv[i + 2];

    uintptr_t sp = build_stack(&prog, &interp, interp_base, g_argc, g_argv);
    printf("ohshim: guest stack  %#lx (sp %#lx)\n", (unsigned long)sp, (unsigned long)sp);

    /* Signal handler for trapped guest syscalls. */
    static char altstack[SIGSTKSZ < 65536 ? 65536 : SIGSTKSZ];
    stack_t ss = { .ss_sp = altstack, .ss_size = sizeof(altstack), .ss_flags = 0 };
    if (sigaltstack(&ss, NULL) != 0) perror("ohshim: sigaltstack");
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = on_sigsys;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);
    if (sigaction(SIGSYS, &sa, NULL) != 0) {
        perror("ohshim: sigaction(SIGSYS)");
        return 4;
    }

    /* Our own code range: everything outside it is guest and gets trapped. */
    if (find_own_range() != 0) {
        fprintf(stderr, "ohshim: could not determine own code range\n");
        return 4;
    }
    printf("ohshim: shim code    [%#lx, %#lx)\n", (unsigned long)g_self_lo, (unsigned long)g_self_hi);
    if (find_vdso_range() == 0) {
        printf("ohshim: kernel vdso  [%#lx, %#lx) allowed for signal return\n",
               (unsigned long)g_vdso_lo, (unsigned long)g_vdso_hi);
    } else {
        g_vdso_lo = g_vdso_hi = 0;
        printf("ohshim: no kernel vdso found; signal return will not work\n");
    }

    if (chdir(g_root) != 0) {
        fprintf(stderr, "ohshim: chdir(%s): %s\n", g_root, strerror(errno));
        return 4;
    }
    if (install_gate(g_self_lo, g_self_hi, g_vdso_lo, g_vdso_hi) != 0) {
        return 4; /* sandbox refused the gate */
    }
    printf("ohshim: seccomp gate installed; entering guest\n");
    fflush(stdout);

    /* The SIGSYS handler switches TPIDR_EL0 back to this value while it runs (see on_sigsys). */
    g_host_tp = read_tpidr_el0();
    enter_guest(entry, sp);
}