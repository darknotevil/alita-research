// mi_voc_lib — capture the mic by dlopen'ing the vendor client lib /system/lib/libmtkvoc.so
// and calling its C entry points directly (it does the HIDL marshalling + correct sequence itself).
// Usage: mi_voc_lib <outfile> <frames> [readParamU32]   Root only.
#include <dlfcn.h>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <cstdlib>
#include <unistd.h>
#include <hwbinder/ProcessState.h>
#include <hwbinder/IPCThreadState.h>
using ::android::hardware::ProcessState;

int main(int argc,char**argv){
  setbuf(stdout,NULL);
  const char* out = argc>1?argv[1]:"/data/local/tmp/voc.pcm";
  int frames = argc>2?atoi(argv[2]):100;
  uint32_t readParam = argc>3?(uint32_t)strtoul(argv[3],0,0):4096;

  ProcessState::initWithMmapSize((size_t)(1ULL<<20));
  ProcessState::self()->startThreadPool();
  fprintf(stderr,"[hwbinder up]\n");
  void* h=dlopen("/system/lib/libmtkvoc.so", RTLD_NOW|RTLD_GLOBAL);
  if(!h){ printf("dlopen fail: %s\n", dlerror()); return 1; }
  auto Init  =(int(*)(void*))       dlsym(h,"a_mtktvapi_voc_MI_VOC_Init");
  auto Open  =(int(*)(void*,void*))  dlsym(h,"a_mtktvapi_voc_MI_VOC_Open");
  auto Read  =(int(*)(int,void*,void*))       dlsym(h,"a_mtktvapi_voc_MI_VOC_Read");
  auto Close =(int(*)(int))         dlsym(h,"a_mtktvapi_voc_MI_VOC_Close");
  auto DeInit=(int(*)())            dlsym(h,"a_mtktvapi_voc_MI_VOC_DeInit");
  printf("syms Init=%p Open=%p Read=%p Close=%p DeInit=%p\n",(void*)Init,(void*)Open,(void*)Read,(void*)Close,(void*)DeInit);
  if(!Init||!Open||!Read){ printf("missing syms\n"); return 2; }

  static uint8_t infobuf[256]; memset(infobuf,0,sizeof(infobuf));
  fprintf(stderr,"[calling Init(buf)]\n"); int ir=Init(infobuf); printf("Init -> %d\n", ir);

  // C OpenParams (16B): chan@0=8, sampleRate@4=16000, pcmFormat@8=0, preproc@12=0
  uint8_t params[16]; memset(params,0,16);
  params[0]=8; *(uint32_t*)(params+4)=16000; *(uint32_t*)(params+8)=0; params[12]=0;
  int handle=-1; fprintf(stderr,"[calling Open(params,&handle)]\n"); int oerr=Open(params,&handle); printf("Open -> err=%d handle=%d\n", oerr, handle);

  // Read loop. Guess sig: Read(handle, &readparams(u32), outbuf, &outlen). outlen in=capacity, out=bytes.
  FILE* f=fopen(out,"wb"); if(!f)printf("fopen %s fail\n",out);
  static uint8_t buf[65536];
  size_t total=0; int got=0,zero=0,err=0;
  for(int i=0;i<frames;i++){
    uint32_t rp=readParam;
    struct { uint32_t size; uint8_t* buf; uint32_t r0,r1; } ro;
    ro.size=sizeof(buf); ro.buf=buf; ro.r0=0; ro.r1=0;
    if(i==0)fprintf(stderr,"[calling Read(h,&rp,&ro)]\n"); int rr=Read(handle, &rp, &ro);
    if(i<3) printf("  Read[%d] rc=%d ro.size=%u\n", i, rr, ro.size);
    if(rr!=0){ err++; if(err>8&&got==0){printf("  (read err, stop)\n");break;} continue; }
    uint32_t n=ro.size;
    if(n==0||n>sizeof(buf)){ zero++; continue; }
    if(f) fwrite(buf,1,n,f); total+=n; got++;
  }
  if(f)fclose(f);
  printf("got=%d zero=%d err=%d totalPCM=%zu -> %s\n",got,zero,err,total,out);

  if(Close) printf("Close -> %d\n", Close(handle));
  if(DeInit)printf("DeInit -> %d\n", DeInit());
  return 0;
}
