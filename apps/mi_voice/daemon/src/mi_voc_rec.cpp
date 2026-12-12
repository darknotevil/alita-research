// mi_voc_rec — capture the far-field mic via MI_VOC HIDL and write raw PCM.
// Usage: mi_voc_rec <outfile> <frames> [openHex16] [readParamsHex]
// Sequence: Init(1) -> Open(3, OPENPARAMS) -> Read(5, handle, READPARAMS) xN -> Close(4) -> DeInit(2)
// Default openHex = {bDoPreprocess=0, SR=16000, ePcmFormat=0, chan=8}. Root only.

#include <hwbinder/ProcessState.h>
#include <hwbinder/IBinder.h>
#include <hwbinder/Parcel.h>
#include <hidl/HidlSupport.h>
#include <hidl/Status.h>
namespace android { namespace hardware {
  status_t writeEmbeddedToParcel(const hidl_string&, Parcel*, size_t, size_t);
  status_t readFromParcel(Status*, const Parcel&);
}}
#include <utils/StrongPointer.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>

using ::android::sp; using ::android::status_t; using ::android::OK;
using ::android::hardware::IBinder; using ::android::hardware::Parcel;
using ::android::hardware::ProcessState; using ::android::hardware::hidl_string;
using ::android::hardware::hidl_vec; using ::android::hardware::Status;

static const char* MGR="android.hidl.manager@1.0::IServiceManager";
static const char* VOC="vendor.mediatek.tv.mtktvvoc@1.0::IMtkTvVoc";

static status_t wS(Parcel&p,const hidl_string&s){size_t h;status_t e=p.writeBuffer(&s,sizeof(s),&h);if(e)return e;return ::android::hardware::writeEmbeddedToParcel(s,&p,h,0);}
static std::vector<uint8_t> hx(const char*h){std::vector<uint8_t>v;if(!h)return v;auto n=[](char c){return c<='9'?c-'0':(c|32)-'a'+10;};for(size_t i=0;h[i]&&h[i+1];i+=2)v.push_back((n(h[i])<<4)|n(h[i+1]));return v;}

static sp<IBinder> getVoc(){
  ProcessState::initWithMmapSize((size_t)(1ULL<<20));
  sp<IBinder> sm=ProcessState::self()->getContextObject(nullptr); if(!sm)return nullptr;
  Parcel d,r; d.writeInterfaceToken(MGR); hidl_string fq(VOC),in("default"); wS(d,fq); wS(d,in);
  if(sm->transact(1,d,&r,0)!=OK)return nullptr;
  Status s; ::android::hardware::readFromParcel(&s,r);
  sp<IBinder> v; r.readNullableStrongBinder(&v); return v;
}

int main(int argc,char**argv){
  if(argc<3){printf("usage: %s <outfile> <frames> [openHex16] [readParamsHex]\n",argv[0]);return 1;}
  const char* out=argv[1];
  int frames=atoi(argv[2]);
  std::vector<uint8_t> op = hx(argc>3?argv[3]:"00000000803e00000000000008000000");
  std::vector<uint8_t> rp = hx(argc>4?argv[4]:nullptr);
  sp<IBinder> voc=getVoc(); if(!voc){printf("no HAL\n");return 2;}

  // Init
  { Parcel d,r; d.writeInterfaceToken(VOC); voc->transact(1,d,&r,0); }

  // Open(3)
  int32_t handle=-1;
  { Parcel d,r; d.writeInterfaceToken(VOC); size_t h; d.writeBuffer(op.data(),op.size(),&h);
    if(voc->transact(3,d,&r,0)!=OK){printf("Open transact fail\n");return 3;}
    Status s; ::android::hardware::readFromParcel(&s,r);
    const uint8_t* rd=(const uint8_t*)r.data();
    if(r.dataSize()>=12) memcpy(&handle,rd+8,4);
    printf("[*] Open ok=%d handle=%d replySize=%zu\n",s.isOk(),handle,(size_t)r.dataSize());
  }
  if(handle<0){printf("bad handle\n");return 4;}

  FILE* f=fopen(out,"wb"); if(!f){printf("fopen %s fail\n",out);}
  size_t total=0; int got=0, empty=0;
  for(int i=0;i<frames;i++){
    Parcel d,r; d.writeInterfaceToken(VOC); d.writeInt32(handle);
    if(!rp.empty()){size_t h; d.writeBuffer(rp.data(),rp.size(),&h);}
    status_t st=voc->transact(5,d,&r,0);
    if(st!=OK){ if(i<3)printf("    Read[%d] transact=%d\n",i,st); empty++; continue; }
    Status s; ::android::hardware::readFromParcel(&s,r);
    uint32_t result=0; r.readUint32(&result);
    // read hidl_vec<uint8_t> pcm
    size_t vparent; const void* vbuf=nullptr;
    if(r.readBuffer(sizeof(hidl_vec<uint8_t>), &vparent, &vbuf)!=OK || !vbuf){ if(i<3)printf("    Read[%d] no vec (result=%u replySz=%zu)\n",i,result,(size_t)r.dataSize()); empty++; continue; }
    const hidl_vec<uint8_t>* vec=(const hidl_vec<uint8_t>*)vbuf;
    size_t n=vec->size();
    if(n==0||n>1<<20){ if(i<3)printf("    Read[%d] vecsize=%zu odd (result=%u)\n",i,n,result); empty++; continue; }
    size_t child; const void* data=nullptr;
    if(r.readEmbeddedBuffer(n,&child,vparent,hidl_vec<uint8_t>::kOffsetOfBuffer,&data)!=OK||!data){ if(i<3)printf("    Read[%d] no embedded (n=%zu)\n",i,n); empty++; continue; }
    if(f) fwrite(data,1,n,f);
    total+=n; got++;
    if(i<2)printf("    Read[%d] result=%u pcmBytes=%zu\n",i,result,n);
  }
  if(f)fclose(f);
  printf("[*] frames got=%d empty=%d totalPCM=%zu bytes -> %s\n",got,empty,total,out);

  // Close + DeInit
  { Parcel d,r; d.writeInterfaceToken(VOC); d.writeInt32(handle); voc->transact(4,d,&r,0); }
  { Parcel d,r; d.writeInterfaceToken(VOC); voc->transact(2,d,&r,0); }
  printf("[*] closed+deinit (clean)\n");
  return 0;
}
