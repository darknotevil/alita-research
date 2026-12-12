/* Temporary ordinary-AV1 initialization probe, not a firmware fix.
 * Vendor MApi Turbo API is invoked inside HAL's existing Utopia process.
 * Restore Turbo immediately after original init, including a failed init.
 */
typedef unsigned int U32;
extern U32 av1_original(void *, void *);
extern void *probe_dlopen(const char *, int);
extern void *probe_dlsym(void *, const char *);
extern int guard_log(int, const char *, const char *, ...);
static int (*set_turbo)(unsigned char);
__attribute__((visibility("hidden")))
U32 guard_component_init(void *handle, void *parameters) {
    guard_log(4, "VPU_RELOAD_PROBE", "Wrapper_init codec=%u",
        parameters ? ((U32 *)parameters)[1] : 0xffffffffu);
    if (!parameters || ((U32 *)parameters)[1] != 22)
        return av1_original(handle, parameters);
    if (!set_turbo) {
        void *library = probe_dlopen("/vendor/lib/libutopia.so", 2);
        if (library) set_turbo = (int (*)(unsigned char))probe_dlsym(
            library, "MApi_VDEC_EX_EnableTurboMode");
    }
    if (!set_turbo) {
        guard_log(6, "VPU_RELOAD_PROBE", "Cannot resolve vendor Turbo API");
        return av1_original(handle, parameters);
    }
    int disabled = set_turbo(0);
    guard_log(4, "VPU_RELOAD_PROBE", "AV1 before original init: Turbo0 result=%d", disabled);
    U32 result = av1_original(handle, parameters);
    int restored = set_turbo(1);
    guard_log(4, "VPU_RELOAD_PROBE", "AV1 after original init: result=%u Turbo1=%d", result, restored);
    return result;
}
