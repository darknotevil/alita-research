// mi_voc_beclear — experiment: open the far-field mic with bDoPreprocess=1 (vendor BeClear:
// AEC + beamforming + NS + AGC) via the libmtkvoc dlopen path, report the Open return code and,
// if it succeeds, the per-frame channel layout (mono cleaned vs 8ch). Always closes card2 cleanly.
// Usage: mi_voc_beclear <chan> <sr> <fmt> <prep> <frames>   (defaults 8 16000 0 1 20). Root only.
#include <dlfcn.h>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <cstdlib>
#include <unistd.h>
#include <hwbinder/ProcessState.h>
using ::android::hardware::ProcessState;

int main(int argc,char**argv){
  setbuf(stdout,NULL);
  int chan  = argc>1?atoi(argv[1]):8;
  int sr    = argc>2?atoi(argv[2]):16000;
  int fmt   = argc>3?atoi(argv[3]):0;
  int prep  = argc>4?atoi(argv[4]):1;
  int frames= argc>5?atoi(argv[5]):20;

  ProcessState::initWithMmapSize((size_t)(1ULL<<20));
  ProcessState::self()->startThreadPool();
  void* h=dlopen("/system/lib/libmtkvoc.so", RTLD_NOW|RTLD_GLOBAL);
  if(!h){ printf("dlopen fail: %s\n",dlerror()); return 1; }
  auto Init  =(int(*)(void*))       dlsym(h,"a_mtktvapi_voc_MI_VOC_Init");
  auto Open  =(int(*)(void*,void*)) dlsym(h,"a_mtktvapi_voc_MI_VOC_Open");
  auto Read  =(int(*)(int,void*,void*)) dlsym(h,"a_mtktvapi_voc_MI_VOC_Read");
  auto Close =(int(*)(int))         dlsym(h,"a_mtktvapi_voc_MI_VOC_Close");
  auto DeInit=(int(*)())            dlsym(h,"a_mtktvapi_voc_MI_VOC_DeInit");
  if(!Init||!Open||!Read){ printf("missing syms\n"); return 2; }

  static uint8_t infobuf[256]; memset(infobuf,0,sizeof(infobuf)); Init(infobuf);
  uint8_t params[16]; memset(params,0,16);
  params[0]=(uint8_t)chan; *(uint32_t*)(params+4)=(uint32_t)sr; *(uint32_t*)(params+8)=(uint32_t)fmt; params[12]=(uint8_t)prep;
  printf("[Open chan=%d sr=%d fmt=%d preprocess=%d]\n",chan,sr,fmt,prep);
  int handle=-1; int oerr=Open(params,&handle);
  printf("Open -> err=%d handle=%d\n",oerr,handle);
  if(oerr!=0){ printf("(open failed; DeInit)\n"); DeInit(); return 0; }

  static uint8_t buf[65536];
  for(int i=0;i<frames;i++){
    uint32_t rp=4096;
    struct { uint32_t size; uint8_t* buf; uint32_t r0,r1; } ro; ro.size=sizeof(buf); ro.buf=buf; ro.r0=ro.r1=0;
    int rr=Read(handle,&rp,&ro);
    uint32_t n=ro.size;
    if(i<4 || i==frames-1){
      // peak across raw int16 samples to gauge level & guess channel count
      int mx=0; const int16_t* s=(const int16_t*)buf; int ns=n/2;
      for(int k=0;k<ns;k++){ int v=s[k]; if(v<0)v=-v; if(v>mx)mx=v; }
      printf("  Read[%d] rc=%d bytes=%u peak=%d (samples=%d)\n",i,rr,n,mx,ns);
    }
    usleep(2000);
  }
  printf("Close -> %d\n", Close(handle));
  printf("DeInit -> %d\n", DeInit());
  printf("(clean)\n");
  return 0;
}
