/* beclear.h — vendor BeClear far-field preprocessing engine (libvoc_preprocess.so)
 *
 * Reverse-engineered from libmi_server.so DWARF (NOT stripped) + disassembly.
 * Target: MStar-Linux "second world", ARM hard-float glibc.
 * All facts cited from:
 *   - DWARF header : voc_preprocess.h  (types) and modules/voc/src/mi_voc.cpp (caller)
 *   - libmi_server.so disasm at the addresses noted below
 *   - JUMP_SLOT relocs: init@0x1e718 set_param@0x1e4e4 routine@0x1fa80 destroy@0x1e97c
 *
 * Engine exports (from `nm -D libvoc_preprocess.so`):
 *   Voc_Preprocess_init      @ 0x50dd0
 *   Voc_Preprocess_routine   @ 0x50fbc
 *   Voc_Preprocess_set_param @ 0x51068
 *   Voc_Preprocess_destroy   @ 0x50f10
 * NEEDED libs: libm.so.6, libc.so.6, libgcc_s.so.1  (no dlopen, no other deps).
 *
 * The engine PARSES voice.par ITSELF (fopen/fread/open imported; it contains all
 * BECLEAR_PARAM:* keys). libmi_server does NOT parse the BeClear section; it only
 * fills channel counts / rate / bit-width and passes the .par path in the config.
 */
#ifndef BECLEAR_H
#define BECLEAR_H
#include <stdint.h>

/* ------------------------------------------------------------------ enums */
/* DWARF DIE 0x3f149 (voc_preprocess.h:46). NOTE: None == -1. */
typedef enum {
    Voc_Preprocess_Output_None  = -1,
    Voc_Preprocess_Output_QCOM  =  0,  /* AEC/NS clean speech stream        */
    Voc_Preprocess_Output_QSR   =  1,  /* secondary / speech-recognition    */
    Voc_Preprocess_Output_UFB   =  2,  /* Unified Far-field Beamform (clean) */
    Voc_Preprocess_Output_Total =  3
} VocPreprocessOutputType;              /* typedef DIE 0x3f178, 4 bytes      */

/* DWARF DIE 0x3f183 (voc_preprocess.h:55) */
typedef enum {
    Voc_Preprocess_Param_None            = 0,
    Voc_Preprocess_Param_OutputType      = 1,  /* arg = VocPreprocessParam_OutputTypeStruct*      */
    Voc_Preprocess_Param_WakeupWordEvent = 2,  /* arg = VocPreprocessParam_WakeupWordEventStruct* */
    Voc_Preprocess_Param_All             = 3
} VocPreprocessParamType;               /* typedef DIE 0x3f1ac, 4 bytes */

/* --------------------------------------------------------------- structs */

/* DWARF DIE 0x3f1b7 (voc_preprocess.h:62), size 0x08.
 * Passed to set_param(handle, Voc_Preprocess_Param_OutputType, &this). */
typedef struct {
    uint32_t                channel_number; /* +0x00 : which output stream index */
    VocPreprocessOutputType output_type;    /* +0x04 : one of the OutputType enum */
} VocPreprocessParam_OutputTypeStruct;

/* DWARF DIE 0x3f1e7 (voc_preprocess.h:68), size 0x10. (seamless/keyword mode) */
typedef struct {
    int64_t beginSampleIndex; /* +0x00 */
    int64_t endSampleIndex;   /* +0x08 */
} VocPreprocessParam_WakeupWordEventStruct;

/* DWARF DIE 0x3f217 (voc_preprocess.h:74), size 0x1c == 28 bytes.
 * THIS is the one and only argument to Voc_Preprocess_init().
 * Field offsets are verified; see per-field notes for how mi_voc fills them. */
typedef struct {
    uint32_t    mic_ch;     /* +0x00  # of mic channels        (=micNumber=4)  */
    uint32_t    spk_ch;     /* +0x04  # of AEC reference chans  (=refNumber=2)  */
    uint32_t    out_ch;     /* +0x08  # of output streams wanted (app choice)   */
    uint32_t    rate;       /* +0x0c  sample rate in Hz         (16000 for VOC) */
    uint32_t    bit;        /* +0x10  bits per sample           (16 for S16_LE) */
    uint32_t    block_size; /* +0x14  *** OUT param: init WRITES the frame len   *
                             *         (samples/channel per routine() call).     *
                             *         Set 0 on input, read back after init.     */
    const char *par_path;   /* +0x18  path to voice.par (engine parses it)       */
} VocPreprocessConfig;

/* Opaque engine handle (DWARF DIE 0x3f278: typedef void* VocPreprocessHandle). */
typedef void *VocPreprocessHandle;

/* ------------------------------------------------------------ prototypes */
/* Signatures recovered from the call sites in libmi_server.so.
 * Return type is the vendor MI_U32 status where noted (0 == success),
 * except init which returns the handle (NULL on failure). */

/* @0x50dd0. Reads voice.par via cfg->par_path, allocates state, and WRITES
 * cfg->block_size with the engine frame length. Returns handle or NULL.
 * Caller: libmi_server _MI_VOC_PreprocessInit, bl @0x9902c, r0=&cfg. */
VocPreprocessHandle Voc_Preprocess_init(VocPreprocessConfig *cfg);

/* @0x51068. param = pointer to the struct matching `type`.
 * Caller: bl @0x9910c (OutputType), @0xa2148/@0xa2510 (WakeupWordEvent).
 * r0=handle, r1=type, r2=param.  Returns MI_U32 status. */
uint32_t Voc_Preprocess_set_param(VocPreprocessHandle handle,
                                  VocPreprocessParamType type,
                                  void *param);

/* @0x50fbc. ONE frame in -> ONE frame out. Blocking, synchronous.
 * Caller: _MI_VOC_PreprocessWorkingTask, bl @0x97c88.
 *   r0 = handle
 *   r1 = in_buf   : interleaved (mic_ch+spk_ch) ch, `bit`-wide, block_size frames
 *   r2 = out_buf  : interleaved (out_ch) ch,        `bit`-wide, block_size frames
 *   r3 = out_size : capacity of out_buf in BYTES (= block_size*out_ch*bit/8)
 * Returns MI_U32 status (0 == success; caller treats non-zero as error). */
uint32_t Voc_Preprocess_routine(VocPreprocessHandle handle,
                                const void *in_buf,
                                void *out_buf,
                                uint32_t out_size);

/* @0x50f10.  Caller: _MI_VOC_Close, bl @0x9d544, r0=handle. */
uint32_t Voc_Preprocess_destroy(VocPreprocessHandle handle);

/* ============================ CALL-SEQUENCE SKELETON ====================== *
 *
 *   VocPreprocessConfig cfg;
 *   memset(&cfg, 0, sizeof cfg);            // mi_voc memsets 28 bytes @0x98de0
 *   cfg.mic_ch     = 4;                     // micNumber  (voice.par)
 *   cfg.spk_ch     = 2;                     // refNumber  (AEC reference chans)
 *   cfg.out_ch     = 1;                     // we want one clean mono stream
 *   cfg.rate       = 16000;                 // MI_VOC_OpenParams.u32SampleRate
 *   cfg.bit        = 16;                    // S16_LE -> 16 (TransferPcmFormatToBits)
 *   cfg.block_size = 0;                     // OUT: filled by init
 *   cfg.par_path   = "/vendor/tvconfig/config/voc/voice.par";
 *
 *   VocPreprocessHandle h = Voc_Preprocess_init(&cfg);
 *   if (!h) { fail; }
 *   // cfg.block_size is now valid (engine frame length, e.g. 256).
 *
 *   // Tell the engine what each output stream should be. mi_voc loops
 *   // channel_number=0..out_ch-1 and requests UFB for each:
 *   for (unsigned c = 0; c < cfg.out_ch; ++c) {
 *       VocPreprocessParam_OutputTypeStruct ot = { c, Voc_Preprocess_Output_UFB };
 *       Voc_Preprocess_set_param(h, Voc_Preprocess_Param_OutputType, &ot);
 *   }
 *
 *   size_t in_bytes  = (size_t)cfg.block_size * (cfg.mic_ch + cfg.spk_ch) * (cfg.bit/8);
 *   size_t out_bytes = (size_t)cfg.block_size *  cfg.out_ch               * (cfg.bit/8);
 *   int16_t *in  = malloc(in_bytes);        // interleaved: m0 m1 m2 m3 r0 r1 ...
 *   int16_t *out = malloc(out_bytes);       // interleaved: out0 (mono)
 *
 *   for (;;) {
 *       capture_one_frame(in, cfg.block_size);   // your 6-ch source
 *       // For mic-only (no echo cancel): zero the last spk_ch channels of `in`.
 *       if (Voc_Preprocess_routine(h, in, out, out_bytes) != 0) break;
 *       consume(out, cfg.block_size);            // clean mono int16 @16k
 *   }
 *
 *   Voc_Preprocess_destroy(h);
 *
 * ========================================================================= */
#endif /* BECLEAR_H */
