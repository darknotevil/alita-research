/* Experimental system-side AV1 input guard for M7642, ordinary AV1 only.
 * No bitstream rewriting. Conservatively rejects risky sequence capabilities.
 * OMX ABI source: AOSP android-9.0.0_r61 OMX_Component.h / OMX_Core.h.
 */
#include "sequence.h"
typedef unsigned int U32;
typedef void *Handle;
typedef U32 (*Empty)(Handle, void *);
typedef U32 (*Deinit)(Handle);
typedef struct {
    U32 size, version;
    void *private_data, *app_data;
    void *get_version, *send_command, *get_parameter, *set_parameter;
    void *get_config, *set_config, *extension_index, *get_state, *tunnel;
    void *use_buffer, *allocate_buffer, *free_buffer;
    Empty empty;
    void *fill_buffer, *set_callbacks;
    Deinit deinit;
} Component;
typedef struct {
    U32 size, version;
    unsigned char *data;
    U32 allocated, filled, offset;
} Buffer;
typedef struct {
    Component *volatile handle;
    Empty original_empty;
    Deinit original_deinit;
    U32 rejected;
} State;
#if __SIZEOF_POINTER__ == 4
_Static_assert(__builtin_offsetof(Component, empty) == 64, "OMX Empty offset");
_Static_assert(__builtin_offsetof(Component, deinit) == 76, "OMX DeInit offset");
_Static_assert(__builtin_offsetof(Buffer, filled) == 16, "OMX filled offset");
#endif
static State states[8];
extern U32 av1_original(Component *, const char *);
extern int guard_log(int, const char *, const char *, ...);
#define BAD_PARAMETER 0x80001005u
#define UNSUPPORTED 0x80001019u

static State *find(Component *h) {
    for (U32 i = 0; i < 8; ++i) if (states[i].handle == h) return &states[i];
    return (State *)0;
}
static U32 guard_empty(Handle handle, void *raw) {
    Component *h = (Component *)handle;
    State *s = find(h);
    if (!s) return BAD_PARAMETER;
    Buffer *b = (Buffer *)raw;
    if (b && b->size >= sizeof(Buffer) && b->data && b->offset <= b->allocated
        && b->filled <= b->allocated - b->offset) {
        struct av1_sequence seq;
        int parsed = av1_scan(b->data + b->offset, b->filled, &seq);
        if (parsed == 1 && seq.sb_size == 64 && seq.max_height > 1088
            && seq.enable_ref_frame_mvs) {
            s->rejected = 1;
            guard_log(5, "M7642_AV1_GUARD",
                "REJECT seq max=%ux%u SB=%u ref_mvs=%u", seq.max_width,
                seq.max_height, seq.sb_size, seq.enable_ref_frame_mvs);
            return UNSUPPORTED;
        }
        if (parsed == 1) guard_log(4, "M7642_AV1_GUARD",
            "PASS seq max=%ux%u SB=%u ref_mvs=%u", seq.max_width,
            seq.max_height, seq.sb_size, seq.enable_ref_frame_mvs);
    }
    if (s->rejected) return UNSUPPORTED;
    return s->original_empty(handle, raw);
}
static U32 guard_deinit(Handle handle) {
    State *s = find((Component *)handle);
    if (!s) return BAD_PARAMETER;
    Deinit original = s->original_deinit;
    U32 result = original(handle);
    /* IL core guarantees DeInit is last call for this handle. */
    s->handle = (Component *)0;
    return result;
}
__attribute__((visibility("hidden")))
U32 guard_component_init(Component *h, const char *name) {
    U32 result = av1_original(h, name);
    if (result) return result;
    /* Exclude secure and Dolby Vision aliases; no access to encrypted buffers. */
    const char *expected = "OMX.MS.AV1.Decoder";
    U32 i = 0;
    if (!name) return 0;
    while (expected[i] && name[i] == expected[i]) ++i;
    if (expected[i] || name[i] || h->size < sizeof(Component)) return 0;
    State *s = (State *)0;
    for (i = 0; i < 8; ++i) {
        if (__sync_bool_compare_and_swap(&states[i].handle, (Component *)0, h)) {
            s = &states[i];
            break;
        }
    }
    if (!s) {
        /* Never leave a successful, untracked decoder in this rare condition. */
        h->deinit(h);
        return 0x80001000u;
    }
    s->original_empty = h->empty;
    s->original_deinit = h->deinit;
    s->rejected = 0;
    h->empty = guard_empty;
    h->deinit = guard_deinit;
    guard_log(4, "M7642_AV1_GUARD", "ATTACHED ordinary AV1 input guard");
    return 0;
}
