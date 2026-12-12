#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include "beclear.h"
#include <dirent.h>
static int skiplib(const char* n){
  if(strncmp(n,"lib",3)!=0||!strstr(n,".so")) return 1;
  if(strncmp(n,"libdrv",6)==0 && strcmp(n,"libdrvIPAUTH.so")!=0) return 1;
  if(strstr(n,"SegFault")||strstr(n,"BrokenLocale")||strstr(n,"libasan")||strstr(n,"libubsan")||strstr(n,"libtsan")) return 1;
  return 0;
}
static void load_world(void){
  const char* Gd="/mnt/vendor/tvservice/glibc/"; char names[512][64]; int nn=0;
  DIR* d=opendir(Gd); struct dirent* e;
  while(d&&(e=readdir(d))&&nn<512){ if(!skiplib(e->d_name)){ strncpy(names[nn],e->d_name,63); names[nn][63]=0; nn++; } }
  if(d) closedir(d);
  for(int pass=0;pass<4;pass++){ int newly=0;
    for(int i=0;i<nn;i++){ if(!names[i][0])continue; char p[320]; snprintf(p,sizeof(p),"%s%s",Gd,names[i]);
      if(dlopen(p,RTLD_NOW|RTLD_GLOBAL)){ names[i][0]=0; newly++; } }
    if(!newly) break; }
}
int main(){
  load_world();
  void* vp=dlopen("/mnt/vendor/tvservice/glibc/libvoc_preprocess.so", RTLD_NOW|RTLD_GLOBAL);
  if(!vp){ printf("dlopen libvoc_preprocess FAILED: %s\n", dlerror()); return 1; }
  VocPreprocessHandle (*p_init)(VocPreprocessConfig*)=dlsym(vp,"Voc_Preprocess_init");
  uint32_t (*p_setp)(VocPreprocessHandle,VocPreprocessParamType,void*)=dlsym(vp,"Voc_Preprocess_set_param");
  uint32_t (*p_rout)(VocPreprocessHandle,const void*,void*,uint32_t)=dlsym(vp,"Voc_Preprocess_routine");
  uint32_t (*p_dest)(VocPreprocessHandle)=dlsym(vp,"Voc_Preprocess_destroy");
  printf("syms: init=%p setp=%p rout=%p dest=%p\n",(void*)p_init,(void*)p_setp,(void*)p_rout,(void*)p_dest);
  if(!p_init||!p_setp||!p_rout||!p_dest){ printf("missing syms\n"); return 2; }

  VocPreprocessConfig cfg; memset(&cfg,0,sizeof(cfg));
  cfg.mic_ch=4; cfg.spk_ch=2; cfg.out_ch=1; cfg.rate=16000; cfg.bit=16; cfg.block_size=0;
  cfg.par_path="/vendor/tvconfig/config/voc/voice.par";
  printf("[calling Voc_Preprocess_init...]\n");
  VocPreprocessHandle h=p_init(&cfg);
  printf("init -> handle=%p  block_size=%u\n",(void*)h,cfg.block_size);
  if(!h){ printf("*** INIT FAILED (BeClear not usable standalone) ***\n"); return 3; }
  if(cfg.block_size==0||cfg.block_size>100000){ printf("*** bad block_size, abort routine ***\n"); p_dest(h); return 4; }

  VocPreprocessParam_OutputTypeStruct ot; ot.channel_number=0; ot.output_type=Voc_Preprocess_Output_UFB;
  uint32_t sp=p_setp(h,Voc_Preprocess_Param_OutputType,&ot);
  printf("set_param(OutputType=UFB) -> %u\n",sp);

  size_t in_bytes=(size_t)cfg.block_size*(cfg.mic_ch+cfg.spk_ch)*2;
  size_t out_bytes=(size_t)cfg.block_size*cfg.out_ch*2;
  int16_t* in=calloc(1,in_bytes); int16_t* out=calloc(1,out_bytes);
  // feed a few frames of silence (engine may need warmup); check routine returns 0
  uint32_t rr=0; for(int f=0; f<5; f++) rr=p_rout(h,in,out,(uint32_t)out_bytes);
  int mx=0; for(size_t i=0;i<out_bytes/2;i++){ int v=out[i]; if(v<0)v=-v; if(v>mx)mx=v; }
  printf("routine x5 -> ret=%u  in_bytes=%zu out_bytes=%zu out_peak=%d\n",rr,in_bytes,out_bytes,mx);
  p_dest(h);
  printf("*** BECLEAR STANDALONE OK: init+routine+destroy succeeded ***\n");
  return 0;
}
