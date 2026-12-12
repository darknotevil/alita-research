// mi_voc_asr — far-field mic (libmtkvoc) -> Vosk offline ASR -> Russian text. Root only.
// Usage: mi_voc_asr <voskModelDir> <libvoskPath> <frames>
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
  const char* modelDir = argc>1?argv[1]:"/data/local/tmp/rumodel";
  const char* voskPath = argc>2?argv[2]:"/data/local/tmp/libvosk.so";
  int frames = argc>3?atoi(argv[3]):300;

  ProcessState::initWithMmapSize((size_t)(1ULL<<20));
  ProcessState::self()->startThreadPool();

  // ---- libmtkvoc (mic capture) ----
  void* mv=dlopen("/system/lib/libmtkvoc.so", RTLD_NOW|RTLD_GLOBAL);
  if(!mv){ printf("dlopen libmtkvoc fail: %s\n",dlerror()); return 1; }
  auto Init =(int(*)(void*))      dlsym(mv,"a_mtktvapi_voc_MI_VOC_Init");
  auto Open =(int(*)(void*,void*))dlsym(mv,"a_mtktvapi_voc_MI_VOC_Open");
  auto Read =(int(*)(int,void*,void*)) dlsym(mv,"a_mtktvapi_voc_MI_VOC_Read");
  auto Close=(int(*)(int))        dlsym(mv,"a_mtktvapi_voc_MI_VOC_Close");
  auto DeInit=(int(*)())          dlsym(mv,"a_mtktvapi_voc_MI_VOC_DeInit");
  if(!Init||!Open||!Read||!Close||!DeInit){ printf("mtkvoc syms missing\n"); return 2; }

  // ---- libvosk (ASR) ----
  void* vk=dlopen(voskPath, RTLD_NOW|RTLD_GLOBAL);
  if(!vk){ printf("dlopen libvosk fail: %s\n",dlerror()); return 3; }
  auto vosk_set_log =(void(*)(int))            dlsym(vk,"vosk_set_log_level");
  auto model_new    =(void*(*)(const char*))   dlsym(vk,"vosk_model_new");
  auto rec_new      =(void*(*)(void*,float))   dlsym(vk,"vosk_recognizer_new");
  auto rec_accept   =(int(*)(void*,const char*,int)) dlsym(vk,"vosk_recognizer_accept_waveform");
  auto rec_result   =(const char*(*)(void*))   dlsym(vk,"vosk_recognizer_result");
  auto rec_final    =(const char*(*)(void*))   dlsym(vk,"vosk_recognizer_final_result");
  auto rec_free     =(void(*)(void*))          dlsym(vk,"vosk_recognizer_free");
  auto model_free   =(void(*)(void*))          dlsym(vk,"vosk_model_free");
  if(!model_new||!rec_new||!rec_accept||!rec_final){ printf("vosk syms missing\n"); return 4; }
  if(vosk_set_log) vosk_set_log(-1);

  fprintf(stderr,"[loading model %s ...]\n",modelDir);
  void* model=model_new(modelDir);
  if(!model){ printf("model load fail (path? %s)\n",modelDir); return 5; }
  void* rec=rec_new(model, 16000.0f);
  fprintf(stderr,"[model+recognizer ready]\n");

  // ---- open mic ----
  static uint8_t infobuf[256]; memset(infobuf,0,sizeof(infobuf)); Init(infobuf);
  uint8_t params[16]; memset(params,0,16);
  int gain=argc>4?atoi(argv[4]):8; int prep=argc>5?atoi(argv[5]):1;
  params[0]=8; *(uint32_t*)(params+4)=16000; *(uint32_t*)(params+8)=0; params[12]=(uint8_t)prep;
  fprintf(stderr,"[gain=%d preprocess=%d]\n",gain,prep);
  FILE* pf=fopen("/data/local/tmp/asr_mono.pcm","wb");
  int handle=-1; int oerr=Open(params,&handle);
  if(oerr!=0){ printf("Open err=%d (card2 busy? need clean card2)\n",oerr); DeInit(); return 6; }
  fprintf(stderr,"[mic open handle=%d, capturing %d frames]\n",handle,frames);

  static uint8_t buf[65536];
  static int16_t mono[8192];
  for(int i=0;i<frames;i++){
    uint32_t rp=4096;
    struct { uint32_t size; uint8_t* buf; uint32_t r0,r1; } ro; ro.size=sizeof(buf); ro.buf=buf; ro.r0=ro.r1=0;
    if(Read(handle,&rp,&ro)!=0) continue;
    uint32_t n=ro.size; if(n==0||n>sizeof(buf)) continue;
    // sum 4 active mic channels (ch0-3), apply gain -> mono
    int nsamp = n/2/8; const int16_t* s=(const int16_t*)buf;
    for(int k=0;k<nsamp;k++){ int v=((int)s[k*8+0]+s[k*8+1]+s[k*8+2]+s[k*8+3])/4; v*=gain; if(v>32767)v=32767; if(v<-32768)v=-32768; mono[k]=(int16_t)v; }
    if(pf) fwrite(mono,2,nsamp,pf);
    int end=rec_accept(rec,(const char*)mono, nsamp*2);
    if(end){ const char* r=rec_result(rec); if(r&&strstr(r,"\"text\"")&&!strstr(r,": \"\"")) printf("partial: %s\n", r); }
  }
  const char* fin=rec_final(rec);
  printf("=== RESULT === %s\n", fin?fin:"(null)");

  if(pf)fclose(pf);
  Close(handle); DeInit();
  if(rec_free)rec_free(rec); if(model_free)model_free(model);
  return 0;
}
