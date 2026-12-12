#!/usr/bin/env python3
"""Build a hash-gated ARM32 OMX guard; writes host artifacts only.

Preserves all original ELF segments and adds RX code plus zero-initialized RW
state. Program headers move into the added RX mapping; PT_PHDR follows them.
No RWX memory, runtime text relocations, new DSO dependency, or partition write.
"""
import argparse,struct,subprocess,hashlib,json,sys
from pathlib import Path
from elftools.elf.elffile import ELFFile
from keystone import Ks,KS_ARCH_ARM,KS_MODE_THUMB
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'av1_driver_research'))
from arm_inspect import Inspector
ROOT=Path(__file__).resolve().parent
ORIGINAL_SHA='94a71f9f78c3b5b4536fa8ebff72d4c28abeef9d1af52290e634009a76760d41'

def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('original',type=Path);p.add_argument('--payload',choices=['guard','reload'],default='guard');p.add_argument('--zig',type=Path,required=True);p.add_argument('--output',type=Path,required=True);a=p.parse_args();a.output.mkdir(parents=True,exist_ok=True)
 data=a.original.read_bytes();assert hashlib.sha256(data).hexdigest()==ORIGINAL_SHA
 inspector=Inspector(a.original);e=inspector.elf
 headers=[list(struct.unpack('<8I',data[e['e_phoff']+i*32:e['e_phoff']+(i+1)*32])) for i in range(e['e_phnum'])]
 # Existing BSS extends to0xaf02c; reserve separate state and RX pages above it.
 rw_end=max(h[2]+h[5] for h in headers if h[0]==1)
 state_va=(rw_end+4095)&~4095;rx_va=state_va+0x1000;rx_file=(len(data)+4095)&~4095
 phnum=len(headers)+2;code_va=rx_va+0x400
 log_plt=next(addr for addr,name in inspector.plt.items() if name=='__android_log_print')
 hook='MS_OMX_AV1Dec_ComponentInit' if a.payload=='guard' else 'Wrapper_MsVdec_Init'
 start=next(s['st_value']&~1 for s in inspector.symbols if s.name==hook)
 prologue='2de9f04f' if a.payload=='guard' else '2de9f043'
 assert data[start:start+4]==bytes.fromhex(prologue)
 push_registers='r4,r5,r6,r7,r8,r9,r10,r11,lr' if a.payload=='guard' else 'r4,r5,r6,r7,r8,r9,lr'
 assembly=f'''.syntax unified
.arch armv7-a
.section .text.trampoline,"ax",%progbits
.thumb
.thumb_func
.global av1_original
.hidden av1_original
av1_original:
  push.w {{{push_registers}}}
  .inst.w 0xf000b800 /* patched host-side after final symbol placement */
.thumb_func
.global guard_log
.hidden guard_log
guard_log:
  bx pc
  nop
.arm
  b original_log
'''
 import_targets={}
 if a.payload=='reload':
  for alias,api in [('probe_dlopen','dlopen'),('probe_dlsym','dlsym')]:
   target=next(addr for addr,name in inspector.plt.items() if name==api)
   import_targets[alias]=target
   assembly+=f'\n.thumb\n.thumb_func\n.global {alias}\n.hidden {alias}\n{alias}:\n bx pc\n nop\n.arm\n b {alias}_target\n'
 (a.output/'trampoline.S').write_text(assembly)
 script=f'''ENTRY(guard_component_init)
original_log = {log_plt};
SECTIONS {{
 . = {code_va};
 .text : {{ *(.text*) *(.rodata*) }}
 .ARM.exidx : {{ *(.ARM.exidx*) }}
 . = {state_va};
 .bss (NOLOAD) : {{ *(.bss*) *(COMMON) }}
 /DISCARD/ : {{ *(.comment) *(.note*) *(.ARM.attributes) }}
}}
'''
 script+='\n'+''.join(f'{name}_target = {target};\n' for name,target in import_targets.items())
 (a.output/'guard.ld').write_text(script)
 cc=[str(a.zig),'cc','-target','thumb-linux-gnueabihf','-mcpu=cortex_a73','-mthumb','-ffreestanding','-fPIE','-fno-builtin','-fno-stack-protector','-fno-unwind-tables','-fno-asynchronous-unwind-tables','-fvisibility=hidden','-Oz','-Wall','-Wextra','-Werror','-I',str(ROOT)]
 objects=[]
 sources=[ROOT/'guard.c',ROOT/'sequence.c'] if a.payload=='guard' else [ROOT/'reload_probe.c']
 for src in sources+[a.output/'trampoline.S']:
  obj=a.output/(src.stem+'.o');subprocess.run(cc+['-c',str(src),'-o',str(obj)],check=True);objects.append(str(obj))
 linked=a.output/'guard.elf'
 subprocess.run(['arm-linux-gnueabihf-ld','-T',str(a.output/'guard.ld'),'--no-undefined','-o',str(linked),*objects],check=True)
 with linked.open('rb') as stream:
  blob_elf=ELFFile(stream);assert not any(s['sh_type'] in ('SHT_REL','SHT_RELA') and s['sh_size'] for s in blob_elf.iter_sections())
  state=blob_elf.get_section_by_name('.bss');assert state['sh_addr']==state_va and state['sh_size']<=0x1000
  sections=[s for s in blob_elf.iter_sections() if s['sh_flags']&2 and s['sh_type']!='SHT_NOBITS'];end=max(s['sh_addr']+s['sh_size'] for s in sections);code=bytearray(end-code_va)
  for s in sections:code[s['sh_addr']-code_va:s['sh_addr']-code_va+s['sh_size']]=s.data()
  symbols=list(blob_elf.get_section_by_name('.symtab').iter_symbols())
  trampoline=next(s['st_value']&~1 for s in symbols if s.name=='av1_original')
  debug_fix_offset=blob_elf.get_section_by_name('.text')['sh_offset']+trampoline+4-code_va
  assert blob_elf['e_entry']&1, 'Injected entry must be Thumb'
  entry=blob_elf['e_entry']&~1
 branch_back=bytes(Ks(KS_ARCH_ARM,KS_MODE_THUMB).asm(f'b.w #{start+4}',trampoline+4)[0])
 assert len(branch_back)==4
 code[trampoline+4-code_va:trampoline+8-code_va]=branch_back
 from capstone import Cs,CS_ARCH_ARM,CS_MODE_THUMB
 check=next(Cs(CS_ARCH_ARM,CS_MODE_THUMB).disasm(branch_back,trampoline+4))
 assert check.mnemonic=='b.w' and int(check.op_str.lstrip('#'),16)==start+4
 debug=bytearray(linked.read_bytes());debug[debug_fix_offset:debug_fix_offset+4]=branch_back;linked.write_bytes(debug)
 if import_targets:
  from capstone import CS_MODE_ARM
  decoder=Cs(CS_ARCH_ARM,CS_MODE_ARM)
  for alias,target in import_targets.items():
   address=next(s['st_value']&~1 for s in symbols if s.name==alias)+4
   ins=next(decoder.disasm(bytes(code[address-code_va:address-code_va+4]),address))
   assert ins.mnemonic=='b' and int(ins.op_str.lstrip('#'),16)==target,(alias,ins.op_str,target)
 assert end-rx_va<0x10000
 rx_size=end-rx_va
 for h in headers:
  if h[0]==6:h[:]=[6,rx_file,rx_va,rx_va,phnum*32,phnum*32,4,4]
 headers.extend([[1,rx_file,rx_va,rx_va,rx_size,rx_size,5,0x1000],[1,rx_file+((rx_size+4095)&~4095),state_va,state_va,0,0x1000,6,0x1000]])
 # ELF LOAD entries must be ordered by ascending virtual address.
 # Bionic uses the LOADs, not order of NOTE/DYNAMIC records.
 load_positions=[i for i,h in enumerate(headers) if h[0]==1];loads=sorted([headers[i] for i in load_positions],key=lambda h:h[2])
 for i,h in zip(load_positions,loads):headers[i]=h
 patched=bytearray(data);struct.pack_into('<I',patched,28,rx_file);struct.pack_into('<H',patched,44,phnum)
 branch=bytes(Ks(KS_ARCH_ARM,KS_MODE_THUMB).asm(f'b.w #{entry}',start)[0]);assert len(branch)==4;patched[start:start+4]=branch
 patched.extend(bytes(rx_file-len(patched)));patched.extend(b''.join(struct.pack('<8I',*h) for h in headers));patched.extend(bytes(rx_file+0x400-len(patched)));patched.extend(code)
 # File offset for zero-filesz BSS segment must not point beyond EOF (linker portability).
 final_size=rx_file+((rx_size+4095)&~4095);patched.extend(bytes(final_size-len(patched)))
 target=a.output/'libOMX.MStar.av1guard.so';target.write_bytes(patched)
 report={'payload':a.payload,'hook_symbol':hook,'original_sha256':ORIGINAL_SHA,'patched_sha256':hashlib.sha256(patched).hexdigest(),'entry':hex(entry),'trampoline':hex(trampoline),'trampoline_branch_back':branch_back.hex(),'original_hook':hex(start),'rx':hex(rx_va),'state':hex(state_va),'state_bytes':state['sh_size'],'original_log_plt':hex(log_plt),'output':str(target)}
 (a.output/'build.json').write_text(json.dumps(report,indent=2)+'\n');print(json.dumps(report,indent=2))
if __name__=='__main__':main()
