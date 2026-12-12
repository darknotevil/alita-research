#!/usr/bin/env python3
"""Inspect current ARM32 vendor ELF functions, PLT veneers and PC-relative strings.

Annotations are hints, not control-flow/data-flow proof. Literal pools can be
printed as instructions; inspect branch targets and raw bytes before patching.
"""
import argparse
from pathlib import Path
import struct
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM, CS_MODE_ARM, CS_MODE_THUMB
from capstone.arm import ARM_OP_REG, ARM_OP_IMM, ARM_OP_MEM, ARM_REG_PC

class Inspector:
    def __init__(self, path):
        self.stream = Path(path).open('rb')
        self.elf = ELFFile(self.stream)
        self.symbols = list(self.elf.get_section_by_name('.dynsym').iter_symbols())
        self.names = {s['st_value'] & ~1:s.name for s in self.symbols if s['st_value']}
        reloc = self.elf.get_section_by_name('.rel.plt')
        table = self.elf.get_section(reloc['sh_link'])
        plt = self.elf.get_section_by_name('.plt')['sh_addr']
        self.plt = {plt+20+12*i:table.get_symbol(r['r_info_sym']).name
                    for i,r in enumerate(reloc.iter_relocations())}
    def read(self, addr, count):
        for seg in self.elf.iter_segments():
            if seg['p_type']=='PT_LOAD' and seg['p_vaddr'] <= addr and addr+count <= seg['p_vaddr']+seg['p_filesz']:
                self.stream.seek(addr-seg['p_vaddr']+seg['p_offset'])
                return self.stream.read(count)
        return b''
    def word(self, addr):
        b=self.read(addr,4)
        return struct.unpack('<I',b)[0] if len(b)==4 else None
    def target(self, addr):
        if addr in self.names:return self.names[addr]
        if addr in self.plt:return self.plt[addr]+'@plt'
        # ARM/Thumb interworking thunk: bx pc; nop; ldr ip,[pc]; add pc,ip,pc
        b=self.read(addr,16)
        if len(b)==16 and b[:12]==bytes.fromhex('7847c04600c09fe50ff08ce0'):
            target=(addr+16+struct.unpack('<i',b[12:])[0])&0xffffffff
            return self.plt.get(target,hex(target))+' via veneer'
        return ''
    def string(self, addr):
        data=self.read(addr,128).split(b'\0')[0]
        if len(data)>3 and all(32<=c<127 or c in (10,13,9) for c in data):
            return repr(data.decode())
        return ''
    def function(self, name):
        s=next(s for s in self.symbols if s.name==name)
        start=s['st_value']&~1
        decoder=Cs(CS_ARCH_ARM,CS_MODE_THUMB if s['st_value']&1 else CS_MODE_ARM)
        decoder.detail=True
        constants={}
        for ins in decoder.disasm(self.read(start,s['st_size']),start):
            ops=ins.operands;note=''
            if ins.mnemonic in ('bl','blx','b','b.w') and ops and ops[0].type==ARM_OP_IMM:
                note=self.target(ops[0].imm&~1)
            if ins.mnemonic.startswith('ldr') and len(ops)==2 and ops[0].type==ARM_OP_REG and ops[1].type==ARM_OP_MEM and ops[1].mem.base==ARM_REG_PC:
                addr=((ins.address+4)&~3)+ops[1].mem.disp
                value=self.word(addr)
                if value is not None:constants[ops[0].reg]=value
            elif ins.mnemonic in ('add','add.w') and len(ops)==2 and ops[1].type==ARM_OP_REG and ops[1].reg==ARM_REG_PC:
                reg=ops[0].reg
                if reg in constants:
                    value=(constants[reg]+ins.address+4)&0xffffffff
                    note+=f' VA={value:#x} '+self.string(value)
                    constants[reg]=value
            print(f'{ins.address:08x}: {ins.bytes.hex():10} {ins.mnemonic:9} {ins.op_str:36} {note}')

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('elf');p.add_argument('symbol');a=p.parse_args()
    Inspector(a.elf).function(a.symbol)
