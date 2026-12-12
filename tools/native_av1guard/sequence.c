#include "sequence.h"

#define OBU_SEQUENCE_HEADER 1

struct br {
    const u8 *d;
    u32 size;   /* bytes */
    u32 pos;    /* bits */
    int err;
};

static u32 f(struct br *b, u32 n)
{
    u32 v = 0;
    if (b->err)
        return 0;
    if (n > 32 || n > b->size * 8u - b->pos) {
        b->err = 1;
        return 0;
    }
    while (n--) {
        u32 byte = b->d[b->pos >> 3];
        u32 bit = (byte >> (7 - (b->pos & 7))) & 1u;
        v = (v << 1) | bit;
        b->pos++;
    }
    return v;
}

static int leb128(const u8 *d, u32 size, u32 *pos_in, u32 *value)
{
    u32 p = *pos_in;
    unsigned long long v = 0;
    int shift = 0;
    int i;
    for (i = 0; i < 8; i++) {
        u8 byte;
        if (p >= size)
            return 0; /* truncated */
        byte = d[p++];
        v |= ((unsigned long long)(byte & 0x7f)) << shift;
        if (!(byte & 0x80)) {
            if (v > 0xFFFFFFFFull)
                return -1;
            *pos_in = p;
            *value = (u32)v;
            return 1;
        }
        shift += 7;
        if (shift >= 56)
            return -1; /* value would exceed 64 bits before next read */
    }
    return -1; /* longer than 8 bytes */
}

static int parse_sequence(const u8 *d, u32 size, struct av1_sequence *out)
{
    struct br b;
    u32 profile, still, reduced, order_hint;

    if (size > 0x1fffffffu) return -1; /* bit position must not overflow */
    b.d = d;
    b.size = size;
    b.pos = 0;
    b.err = 0;

    profile = f(&b, 3);
    if (b.err)
        return 0; /* truncated: unknown */
    if (profile > 2)
        return -1; /* reserved */
    still = f(&b, 1);
    reduced = f(&b, 1);
    if (reduced && !still)
        return -1; /* reduced header requires still_picture */

    if (reduced) {
        if (f(&b, 5), b.err)
            return 0;
    } else {
        u32 timing, iddp, ops, i, decoder_model = 0, delay_bits = 0;
        timing = f(&b, 1);
        if (b.err)
            return 0;
        if (timing) {
            f(&b, 32); f(&b, 32);
            if (f(&b, 1)) {
                u32 zeros = 0;
                while (zeros < 32 && !b.err && !f(&b, 1)) ++zeros;
                if (zeros < 32) f(&b, zeros);
            }
            decoder_model = f(&b, 1);
            if (decoder_model) {
                delay_bits = f(&b, 5) + 1;
                f(&b, 32); f(&b, 5); f(&b, 5);
            }
            if (b.err) return 0;
        }
        iddp = f(&b, 1);
        ops = f(&b, 5) + 1;
        for (i = 0; i < ops; i++) {
            u32 lvl;
            if (f(&b, 12), b.err) /* operating_point_idc */
                return 0;
            lvl = f(&b, 5);
            if (b.err)
                return 0;
            if (lvl > 7 && (f(&b, 1), b.err)) /* seq_tier */
                return 0;
            if (decoder_model && f(&b, 1)) {
                f(&b, delay_bits); f(&b, delay_bits); f(&b, 1);
            }
            if (b.err) return 0;
            if (iddp) {
                u32 flag = f(&b, 1);
                if (b.err)
                    return 0;
                if (flag && (f(&b, 4), b.err))
                    return 0;
            }
        }
    }

    {
        u32 wbits = f(&b, 4) + 1;
        u32 hbits = f(&b, 4) + 1;
        u32 w, h;
        if (b.err)
            return 0;
        w = f(&b, wbits);
        h = f(&b, hbits);
        if (b.err)
            return 0;
        out->max_width = w + 1;
        out->max_height = h + 1;
    }

    if (!reduced) {
        if (f(&b, 1)) { f(&b, 4); f(&b, 3); }
        if (b.err) return 0;
    }

    out->sb_size = f(&b, 1) ? 128u : 64u;
    if (b.err)
        return 0;
    if (f(&b, 1), b.err) /* enable_filter_intra */
        return 0;
    if (f(&b, 1), b.err) /* enable_intra_edge_filter */
        return 0;

    if (reduced) {
        out->enable_ref_frame_mvs = 0;
        return 1;
    }

    if (f(&b, 1), b.err) /* enable_interintra_comp */
        return 0;
    if (f(&b, 1), b.err) /* enable_masked_comp */
        return 0;
    if (f(&b, 1), b.err) /* enable_warped_motion */
        return 0;
    if (f(&b, 1), b.err) /* enable_dual_filter */
        return 0;

    order_hint = f(&b, 1);
    if (b.err)
        return 0;
    if (order_hint) {
        if (f(&b, 1), b.err) /* enable_jnt_comp */
            return 0;
        out->enable_ref_frame_mvs = f(&b, 1);
        if (b.err)
            return 0;
    } else {
        out->enable_ref_frame_mvs = 0;
    }

    /* Fields needed are parsed; stop here. */
    return 1;
}

static int scan_obus(const u8 *d, u32 size, struct av1_sequence *out)
{
    u32 p = 0;

    while (p < size) {
        u8 hdr;
        u32 type, has_size, ext, obu_size, payload_start;
        int rc;

        hdr = d[p++];
        if (hdr & 0x81)
            return -1; /* forbidden bit */
        type = (hdr >> 3) & 0xF;
        ext = hdr & 0x04;
        has_size = hdr & 0x02;

        if (ext) {
            if (p >= size)
                return 0; /* truncated */
            if (d[p++] & 7) return -1;
        }
        if (has_size) {
            rc = leb128(d, size, &p, &obu_size);
            if (rc < 0)
                return -1;
            if (rc == 0)
                return 0;
        } else {
            obu_size = size - p;
        }

        if (p > size || obu_size > size - p)
            return 0; /* truncated payload */
        payload_start = p;
        p += obu_size;

        if (type == OBU_SEQUENCE_HEADER) {
            rc = parse_sequence(d + payload_start, obu_size, out);
            if (rc == 1)
                return 1;
            if (rc == -1)
                return -1;
            return 0; /* sequence header seen but truncated/unsupported */
        }
    }
    return 0; /* no sequence header OBU found */
}

int av1_scan(const unsigned char *data, unsigned int size,
             struct av1_sequence *out)
{
    if (!data || !out)
        return -1;
    if (size < 1)
        return 0;

    if (data[0] == 0x81) {
        /* av1C box body: marker=1,version=1 then OBUs from offset 4 */
        if (size < 4)
            return 0;
        return scan_obus(data + 4, size - 4, out);
    }
    return scan_obus(data, size, out);
}

int av1_parse_sequence(const unsigned char *data, unsigned int size,
                       struct av1_sequence *out)
{
    if (!data || !out)
        return -1;
    return parse_sequence(data, size, out);
}
