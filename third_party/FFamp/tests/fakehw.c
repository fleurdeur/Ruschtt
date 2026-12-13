#include <errno.h>
#include <poll.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/timerfd.h>
#include <time.h>
#include <unistd.h>

typedef struct _snd_pcm snd_pcm_t;
typedef struct _snd_config snd_config_t;
typedef struct _snd_pcm_hw_params snd_pcm_hw_params_t;
typedef struct _snd_pcm_sw_params snd_pcm_sw_params_t;
typedef struct _snd_output snd_output_t;
typedef unsigned long snd_pcm_uframes_t;
typedef long snd_pcm_sframes_t;
typedef int snd_pcm_stream_t;
typedef int snd_pcm_state_t;
typedef int snd_pcm_access_t;
typedef int snd_pcm_format_t;
typedef struct { void *addr; unsigned int first; unsigned int step; } snd_pcm_channel_area_t;
typedef struct snd_pcm_ioplug snd_pcm_ioplug_t;

typedef struct {
    int (*start)(snd_pcm_ioplug_t *);
    int (*stop)(snd_pcm_ioplug_t *);
    snd_pcm_sframes_t (*pointer)(snd_pcm_ioplug_t *);
    snd_pcm_sframes_t (*transfer)(snd_pcm_ioplug_t *, const snd_pcm_channel_area_t *, snd_pcm_uframes_t, snd_pcm_uframes_t);
    int (*close)(snd_pcm_ioplug_t *);
    int (*hw_params)(snd_pcm_ioplug_t *, snd_pcm_hw_params_t *);
    int (*hw_free)(snd_pcm_ioplug_t *);
    int (*sw_params)(snd_pcm_ioplug_t *, snd_pcm_sw_params_t *);
    int (*prepare)(snd_pcm_ioplug_t *);
    int (*drain)(snd_pcm_ioplug_t *);
    int (*pause)(snd_pcm_ioplug_t *, int);
    int (*resume)(snd_pcm_ioplug_t *);
    int (*poll_descriptors_count)(snd_pcm_ioplug_t *);
    int (*poll_descriptors)(snd_pcm_ioplug_t *, struct pollfd *, unsigned int);
    int (*poll_revents)(snd_pcm_ioplug_t *, struct pollfd *, unsigned int, unsigned short *);
    void (*dump)(snd_pcm_ioplug_t *, snd_output_t *);
    int (*delay)(snd_pcm_ioplug_t *, snd_pcm_sframes_t *);
    void *query_chmaps;
    void *get_chmap;
    void *set_chmap;
} snd_pcm_ioplug_callback_t;

struct snd_pcm_ioplug {
    unsigned int version;
    const char *name;
    unsigned int flags;
    int poll_fd;
    unsigned int poll_events;
    unsigned int mmap_rw;
    const snd_pcm_ioplug_callback_t *callback;
    void *private_data;
    snd_pcm_t *pcm;
    snd_pcm_stream_t stream;
    snd_pcm_state_t state;
    volatile snd_pcm_uframes_t appl_ptr;
    volatile snd_pcm_uframes_t hw_ptr;
    int nonblock;
    snd_pcm_access_t access;
    snd_pcm_format_t format;
    unsigned int channels;
    unsigned int rate;
    snd_pcm_uframes_t period_size;
    snd_pcm_uframes_t buffer_size;
};

int snd_pcm_ioplug_create(snd_pcm_ioplug_t *, const char *, snd_pcm_stream_t, int);
int snd_pcm_ioplug_delete(snd_pcm_ioplug_t *);
int snd_pcm_ioplug_set_param_list(snd_pcm_ioplug_t *, int, unsigned int, const unsigned int *);
int snd_pcm_ioplug_set_param_minmax(snd_pcm_ioplug_t *, int, unsigned int, unsigned int);

typedef struct {
    snd_pcm_ioplug_t io;
    struct timespec began;
    int running;
    int xrun;
} Fake;

static uint64_t elapsed(Fake *f) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    double s = (now.tv_sec - f->began.tv_sec) + (now.tv_nsec - f->began.tv_nsec) / 1e9;
    const char *speed = getenv("FAKEHW_SPEED");
    return (uint64_t)(s * f->io.rate * (speed ? atof(speed) : 1.0));
}

static int arm(Fake *f, int on) {
    struct itimerspec t;
    memset(&t, 0, sizeof t);
    if (on) t.it_value.tv_nsec = t.it_interval.tv_nsec = 5000000;
    return timerfd_settime(f->io.poll_fd, 0, &t, NULL);
}

static int fake_start(snd_pcm_ioplug_t *io) {
    Fake *f = io->private_data;
    clock_gettime(CLOCK_MONOTONIC, &f->began);
    f->running = 1;
    return arm(f, 1);
}

static int fake_stop(snd_pcm_ioplug_t *io) {
    Fake *f = io->private_data;
    f->running = 0;
    return arm(f, 0);
}

static snd_pcm_sframes_t fake_pointer(snd_pcm_ioplug_t *io) {
    Fake *f = io->private_data;
    const char *at = getenv("FAKEHW_OVERRUN_AT");
    if (f->running && at && !f->xrun && elapsed(f) > atof(at) * io->rate) {
        f->xrun = 1;
        return -EPIPE;
    }
    return f->running ? (snd_pcm_sframes_t)(elapsed(f) % io->buffer_size) : 0;
}

static snd_pcm_sframes_t fake_transfer(snd_pcm_ioplug_t *io, const snd_pcm_channel_area_t *areas, snd_pcm_uframes_t offset, snd_pcm_uframes_t size) {
    char *at = (char *)areas[0].addr + (areas[0].first + areas[0].step * offset) / 8;
    memset(at, 0, size * io->channels * 2);
    return size;
}

static int fake_revents(snd_pcm_ioplug_t *io, struct pollfd *pfd, unsigned int nfds, unsigned short *revents) {
    uint64_t ticks;
    if (read(io->poll_fd, &ticks, sizeof ticks) < 0 && errno != EAGAIN) return -errno;
    *revents = nfds && (pfd[0].revents & POLLIN) ? POLLIN : 0;
    return 0;
}

static int fake_close(snd_pcm_ioplug_t *io) {
    Fake *f = io->private_data;
    close(io->poll_fd);
    free(f);
    return 0;
}

static const snd_pcm_ioplug_callback_t calls = {
    .start = fake_start, .stop = fake_stop, .pointer = fake_pointer, .transfer = fake_transfer, .close = fake_close, .poll_revents = fake_revents,
};

int _snd_pcm_fakehw_open(snd_pcm_t **pcmp, const char *name, snd_config_t *root, snd_config_t *conf, snd_pcm_stream_t stream, int mode) {
    if (stream != 1) return -EINVAL;
    Fake *f = calloc(1, sizeof *f);
    if (!f) return -ENOMEM;
    f->io.version = (1 << 16) | (0 << 8) | 2;
    f->io.name = "fake hardware capture";
    f->io.callback = &calls;
    f->io.private_data = f;
    f->io.poll_fd = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
    f->io.poll_events = POLLIN;
    int err = snd_pcm_ioplug_create(&f->io, name, stream, mode);
    if (err < 0) { close(f->io.poll_fd); free(f); return err; }
    static const unsigned int access[] = {3};
    static const unsigned int format[] = {2};
    snd_pcm_ioplug_set_param_list(&f->io, 0, 1, access);
    snd_pcm_ioplug_set_param_list(&f->io, 1, 1, format);
    snd_pcm_ioplug_set_param_minmax(&f->io, 2, 2, 2);
    snd_pcm_ioplug_set_param_minmax(&f->io, 3, 48000, 48000);
    snd_pcm_ioplug_set_param_minmax(&f->io, 4, 256, 65536);
    snd_pcm_ioplug_set_param_minmax(&f->io, 5, 4096, 262144);
    snd_pcm_ioplug_set_param_minmax(&f->io, 6, 2, 64);
    *pcmp = f->io.pcm;
    return 0;
}

char __snd_pcm_fakehw_open_dlsym_pcm_001;
