#ifndef AV1_SEQUENCE_H
#define AV1_SEQUENCE_H

#ifdef __cplusplus
extern "C" {
#endif

typedef unsigned char u8;
typedef unsigned int u32;

struct av1_sequence {
    u32 max_width;
    u32 max_height;
    u32 sb_size;              /* 64 or 128 */
    u32 enable_ref_frame_mvs; /* 0 or 1 */
};

/*
 * Scan a buffer of raw OBU stream data, or an av1C box body (bytes
 * 0x81 profile_level ... followed by OBUs).  Returns 1 if a sequence header was
 * parsed, 0 if no complete identifiable sequence header was found
 * (unknown/truncated), -1 on malformed data.
 */
int av1_scan(const unsigned char *data, unsigned int size,
             struct av1_sequence *out);

/*
 * Parse a raw sequence-header OBU payload (the bits following the OBU
 * header / size field).  Same return convention as av1_scan for a
 * single OBU payload.
 */
int av1_parse_sequence(const unsigned char *data, unsigned int size,
                       struct av1_sequence *out);

#ifdef __cplusplus
}
#endif

#endif /* AV1_SEQUENCE_H */
