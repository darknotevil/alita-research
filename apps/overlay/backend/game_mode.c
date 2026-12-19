// Display-only reader for the verified alita 7403 ARMv7 MI_DISP ABI.
#include <dlfcn.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/system_properties.h>
#include <time.h>
#include <unistd.h>

typedef uint32_t (*Init)(const void *);
typedef uint32_t (*Lookup)(const void *, int32_t *);
typedef uint32_t (*Query)(int32_t, uint32_t, const void *, void *);

static int game_mode(Lookup find, Query get) {
    char name[64] = "MI_DISP_HD0";
    struct { char *name; uint32_t pad[63]; } window = {name, {0}};
    int32_t handle = -1;
    if (find(&window, &handle) || handle != 0x36000000) return -1;
    // The getter writes one byte. Reject an untouched buffer or a different ABI.
    uint32_t out[256];
    memset(out, 0xa5, sizeof(out));
    if (get(handle, 9, NULL, out) || (out[0] >> 8) != 0xa5a5a5) return -1;
    return (out[0] & 255) <= 1 ? (int)(out[0] & 255) : -1;
}

static int display_ready(void) {
    char value[PROP_VALUE_MAX];
    return __system_property_get("sys.boot_completed", value) && !strcmp(value, "1") &&
           __system_property_get("init.svc.mstarmmdisp", value) && !strcmp(value, "running");
}

static int monitor(void) {
    pid_t owner = getppid();
    if (owner <= 1 || prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != owner) return 1;
    char prop[PROP_VALUE_MAX];
    if (getuid() || !__system_property_get("ro.product.device", prop) || strcmp(prop,"alita") ||
        !__system_property_get("ro.build.version.incremental", prop) || strcmp(prop,"7403")) return 2;
    while (getppid() == owner && !display_ready()) sleep(2);
    if (getppid() != owner) return 1;
    alarm(5);
    void *lib = dlopen("/vendor/lib/libmi3.so", RTLD_NOW);
    if (!lib) return 3;
    Init init = (Init)dlsym(lib, "MI_DISP_Init");
    Lookup find = (Lookup)dlsym(lib, "MI_DISP_GetHandle");
    Query get = (Query)dlsym(lib, "MI_DISP_GetPictureParam");
    if (!init || !find || !get) return 4;
    uint32_t rc = init(NULL);
    if (rc != 0 && rc != 2) return 5;
    while (getppid() == owner && display_ready()) {
        alarm(4);
        struct timespec ts;
        if (clock_gettime(CLOCK_BOOTTIME, &ts)) return 6;
        int value = game_mode(find, get);
        if (printf("PQGM %lld %d\n", (long long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000, value) < 0 ||
            fflush(stdout)) return 7;
        alarm(0);
        sleep(value < 0 ? 10 : 1);
    }
    return 0;
}

int main(void) {
    _exit(monitor());
}
