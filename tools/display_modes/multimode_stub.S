.syntax unified
.arch armv7-a
.thumb
.text
.balign 4
.global multimode_stub
.type multimode_stub, %function
.thumb_func
multimode_stub:
    /* Entry replaces BLX ip + LDR r0,[r4] at primary constructor.
     * r0=this, r1=w, r2=h, r3=old period; [entry sp]=dpiX,dpiY.
     * Six saved registers +16 bytes preserve 8-byte SP alignment.
     */
    push {r4-r8, lr}
    sub sp, sp, #16
    mov r4, r0
    mov r5, r1
    mov r6, r2
    mov r7, ip
    ldr r0, [sp, #40]
    ldr r1, [sp, #44]
    strd r0, r1, [sp]
    adr.w r8, periods
next_period:
    ldr r3, [r8], #4
    cbz r3, finished
    mov r0, r4
    mov r1, r5
    mov r2, r6
    blx r7
    b next_period
finished:
    /* Displaced LDR. Return to constructor's LDR r1,[r0,#20]. */
    ldr r0, [r4]
    add sp, sp, #16
    pop {r4-r8, pc}
.size multimode_stub, . - multimode_stub
.balign 4
periods:
.include "periods.inc"
.word 0
