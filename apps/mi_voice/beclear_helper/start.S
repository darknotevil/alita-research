.text
.global _start
.type _start,%function
_start:
    mov   fp, #0
    mov   lr, #0
    ldr   r1, [sp]          @ argc
    add   r2, sp, #4        @ argv
    mov   r0, sp            @ temp: original sp (stack_end)
    sub   sp, sp, #16       @ reserve stack-arg space (8-byte aligned)
    mov   r3, #0
    str   r3, [sp, #0]      @ fini = 0
    str   r3, [sp, #4]      @ rtld_fini = 0
    str   r0, [sp, #8]      @ stack_end = original sp
    ldr   r0, =main         @ main
    mov   r3, #0            @ init = 0
    bl    __libc_start_main
    b     .
