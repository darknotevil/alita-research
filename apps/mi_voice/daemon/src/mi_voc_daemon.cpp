// mi_voc_daemon — root TCP service on 127.0.0.1:PORT. Loads Vosk once; per request captures the
// far-field mic (libmtkvoc) for N seconds at a given gain, recognizes (Vosk RU), returns level+text+PCM.
// Request line:  "<gain> <seconds>\n"
// Response:      "LEVEL <max>\nTEXT <recognized>\nPCM <nbytes>\n" followed by <nbytes> of 16kHz mono S16LE.
// Run as root: /data/local/tmp/mi_voc_daemon <modelDir> <libvoskPath> [port]
#include <dlfcn.h>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <cstdlib>
#include <string>
#include <vector>
#include <unistd.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <hwbinder/ProcessState.h>
using ::android::hardware::ProcessState;

static int (*Init)(void*); static int (*Open)(void*,void*);
static int (*Read)(int,void*,void*); static int (*Close)(int); static int (*DeInit)();
static void* (*model_new)(const char*); static void* (*rec_new)(void*,float);
static int (*rec_accept)(void*,const char*,int); static const char* (*rec_result)(void*);
static const char* (*rec_final)(void*); static void (*rec_free)(void*);
static void* g_model=nullptr;

// ---- WebRTC audio preprocessing (vendor /vendor/lib/libwebrtc_audio_preprocessing.so) ----
// Fixed-point noise suppression (NSX) + automatic gain control (AGC), legacy band-based C API.
struct WebRtcAgcConfig { int16_t targetLevelDbfs; int16_t compressionGaindB; uint8_t limiterEnable; };
static int  (*Nsx_Create)(void**); static int (*Nsx_Init)(void*,uint32_t);
static int  (*Nsx_set_policy)(void*,int);
static void (*Nsx_Process)(void*,const int16_t* const*,int,int16_t* const*);
static int  (*Nsx_Free)(void*);
static int  (*Agc_Create)(void**); static int (*Agc_Init)(void*,int32_t,int32_t,int16_t,uint32_t);
static int  (*Agc_set_config)(void*,WebRtcAgcConfig);
static int  (*Agc_Process)(void*,const int16_t* const*,size_t,size_t,int16_t* const*,int32_t,int32_t*,int16_t,uint8_t*);
static int  (*Agc_Free)(void*);
static bool g_webrtc=false;

// run NSX and/or AGC over a mono 16k S16 buffer in place, in 10ms (160-sample) blocks.
// mode: 1 = NS only, 2 = NS + AGC. Returns new peak level.
static int preprocess(std::vector<int16_t>& pcm, int mode){
    if(!g_webrtc || mode<=0 || pcm.empty()) return 0;
    const int BLK=160; void *ns=nullptr,*agc=nullptr;
    if(Nsx_Create(&ns)!=0) ns=nullptr; else { Nsx_Init(ns,16000); Nsx_set_policy(ns,2); }
    if(mode>=2){
        if(Agc_Create(&agc)!=0) agc=nullptr;
        else { Agc_Init(agc,0,255,2,16000); WebRtcAgcConfig c{3,25,1}; Agc_set_config(agc,c); }
    }
    int16_t* d=pcm.data(); size_t n=pcm.size(), mx=0;
    for(size_t off=0; off+BLK<=n; off+=BLK){
        int16_t* b=d+off; const int16_t* in[1]={b}; int16_t* out[1]={b};
        if(ns)  Nsx_Process(ns,in,1,out);
        if(agc){ int32_t om=0; uint8_t sat=0; Agc_Process(agc,in,1,BLK,out,0,&om,0,&sat); }
    }
    if(ns)  Nsx_Free(ns);
    if(agc) Agc_Free(agc);
    for(size_t i=0;i<n;i++){ int v=d[i]; if(v<0)v=-v; if((size_t)v>mx)mx=v; }
    return (int)mx;
}

// extract "text" value from Vosk JSON (simple)
static std::string jtext(const char* j){ if(!j)return ""; const char* p=strstr(j,"\"text\""); if(!p)return ""; p=strchr(p,':'); if(!p)return ""; p=strchr(p,'"'); if(!p)return ""; p++; const char* e=strchr(p,'"'); if(!e)return ""; return std::string(p,e-p); }

// capture + recognize one request; returns level via *lvl, text via return, gained mono PCM via pcm.
// mode: 0 = raw (digital gain only), 1 = + noise suppression, 2 = + NS + AGC.
// vad: true = stop after speech ends (endpointing); false = fixed `seconds` capture.
// vadSilFrames = trailing-silence frames to end; vadThreshMult = speech threshold multiplier (noiseFloor*mult).
static std::string doRecognize(int gain, int seconds, int mode, bool vad, int vadSilFrames, int vadThreshMult, int* lvl, std::vector<int16_t>& pcm){
    pcm.clear();
    static uint8_t infobuf[256]; memset(infobuf,0,sizeof(infobuf)); Init(infobuf);
    // NOTE: MI_VOC_Open reads OPENPARAMS with an 8-byte-aligned access (ldrd) -> params MUST be 8-aligned, else SIGBUS
    alignas(8) uint8_t params[16]; memset(params,0,16); params[0]=8; *(uint32_t*)(params+4)=16000; *(uint32_t*)(params+8)=0; params[12]=0;
    int handle=-1; if(Open(params,&handle)!=0){ *lvl=-1; return "(mic open failed - TV asleep?)"; }
    int maxFrames = seconds*63; if(maxFrames<10)maxFrames=10; if(maxFrames>1200)maxFrames=1200;
    pcm.reserve((size_t)maxFrames*2048);
    static uint8_t buf[65536]; static int16_t mono[8192];
    int mx=0;
    // VAD / endpointing (~16 ms per frame @16k): estimate noise, wait for speech, stop on trailing silence
    const int NF_FRAMES=6, PRE_TIMEOUT=252;                 // 100ms noise est, ~4s pre-speech give-up
    const int END_SIL = vadSilFrames>0 ? vadSilFrames : 44; // trailing silence (from vadSilMs)
    const int THMULT  = vadThreshMult>=2 ? vadThreshMult : 4;
    long noiseSum=0; int noiseFloor=0, state=0, silRun=0, spRun=0, framesUsed=0; const char* endReason="max";
    for(int i=0;i<maxFrames;i++){
        uint32_t rp=4096; struct{uint32_t size;uint8_t*buf;uint32_t a,b;}ro; ro.size=sizeof(buf); ro.buf=buf; ro.a=ro.b=0;
        if(Read(handle,&rp,&ro)!=0) continue; uint32_t n=ro.size; if(!n||n>sizeof(buf))continue;
        int ns=n/2/8; const int16_t* s=(const int16_t*)buf; long sumAbs=0;
        for(int k=0;k<ns;k++){ int v=((int)s[k*8]+s[k*8+1]+s[k*8+2]+s[k*8+3])/4; v*=gain; if(v>32767)v=32767; if(v<-32768)v=-32768; int a=v<0?-v:v; if(a>mx)mx=a; sumAbs+=a; mono[k]=(int16_t)v; }
        pcm.insert(pcm.end(), mono, mono+ns); framesUsed=i+1;
        if(vad){
            int lvlF = ns ? (int)(sumAbs/ns) : 0;
            if(i<NF_FRAMES){ noiseSum+=lvlF; if(i==NF_FRAMES-1) noiseFloor=(int)(noiseSum/NF_FRAMES); continue; }
            int speechThresh = noiseFloor*THMULT + 300, silThresh = noiseFloor*2 + 120;
            if(state==0){ // debounce: need 3 consecutive speech frames to start (ignore ambient transients)
                if(lvlF>speechThresh){ if(++spRun>=3){ state=1; silRun=0; } }
                else { spRun=0; if(i>=PRE_TIMEOUT){ endReason="no-speech"; break; } }
            } else { if(lvlF<silThresh){ if(++silRun>=END_SIL){ endReason="endpoint"; break; } } else silRun=0; }
        }
    }
    Close(handle); DeInit();
    if(vad) printf("[vad noiseFloor=%d framesUsed=%d(~%dms) end=%s]\n", noiseFloor, framesUsed, framesUsed*16, endReason);

    // preprocess the whole buffer (NS/AGC) before recognition, so playback reflects it too
    int pmx=preprocess(pcm, mode);
    if(pmx>0) mx=pmx;

    // recognize the (possibly cleaned) buffer
    void* rec=rec_new(g_model,16000.0f);
    std::string full;
    const size_t CH=3200; // feed in ~200ms chunks
    for(size_t off=0; off<pcm.size(); off+=CH){
        size_t m=pcm.size()-off; if(m>CH)m=CH;
        if(rec_accept(rec,(const char*)(pcm.data()+off), (int)(m*2))){
            std::string t=jtext(rec_result(rec)); if(!t.empty()){ if(!full.empty())full+=" "; full+=t; }
        }
    }
    std::string t=jtext(rec_final(rec)); if(!t.empty()){ if(!full.empty())full+=" "; full+=t; }
    if(rec_free)rec_free(rec);

    *lvl=mx; return full.empty()?"(тишина / не распознано)":full;
}

// write all bytes to fd, tolerating partial writes
static bool writeAll(int fd, const void* p, size_t n){
    const uint8_t* b=(const uint8_t*)p; size_t off=0;
    while(off<n){ ssize_t w=write(fd, b+off, n-off); if(w<=0) return false; off+=w; }
    return true;
}

// persisted defaults used by the "REC" path (the RecognitionService / mic button)
// file line: gain mode capmode fixedSecs vadMax vadSilMs vadThresh
static int g_gain=100, g_mode=1;
static int g_capmode=0;    // 0 = VAD (endpointing), 1 = fixed duration
static int g_fixedSecs=3;  // fixed-mode capture length
static int g_vadMax=10;    // VAD safety cap (max seconds)
static int g_vadSilMs=700; // VAD trailing-silence to end (ms)
static int g_vadThresh=4;  // VAD speech threshold = noiseFloor*this + 300
static const char* SETTINGS_PATH="/data/local/tmp/voc_settings";
static int clampi(int v,int lo,int hi){ return v<lo?lo:(v>hi?hi:v); }
static void load_settings(){
    FILE* f=fopen(SETTINGS_PATH,"r"); if(!f)return;
    int g=g_gain,m=g_mode,cap=g_capmode,fx=g_fixedSecs,vm=g_vadMax,vs=g_vadSilMs,vt=g_vadThresh;
    int n=fscanf(f,"%d %d %d %d %d %d %d",&g,&m,&cap,&fx,&vm,&vs,&vt); fclose(f);
    if(n>=2){ g_gain=clampi(g,1,200); g_mode=clampi(m,0,2); }
    if(n>=7){ g_capmode=clampi(cap,0,1); g_fixedSecs=clampi(fx,1,15); g_vadMax=clampi(vm,3,15); g_vadSilMs=clampi(vs,200,2000); g_vadThresh=clampi(vt,2,8); }
}
static void save_settings(int g,int m,int cap,int fx,int vm,int vs,int vt){
    g_gain=clampi(g,1,200); g_mode=clampi(m,0,2); g_capmode=clampi(cap,0,1); g_fixedSecs=clampi(fx,1,15);
    g_vadMax=clampi(vm,3,15); g_vadSilMs=clampi(vs,200,2000); g_vadThresh=clampi(vt,2,8);
    FILE* f=fopen(SETTINGS_PATH,"w"); if(f){ fprintf(f,"%d %d %d %d %d %d %d\n",g_gain,g_mode,g_capmode,g_fixedSecs,g_vadMax,g_vadSilMs,g_vadThresh); fclose(f);} }

int main(int argc,char**argv){
    setbuf(stdout,NULL);
    const char* modelDir=argc>1?argv[1]:"/data/local/tmp/rumodel/vosk-model-small-ru-0.22";
    const char* voskPath=argc>2?argv[2]:"/data/local/tmp/libvosk.so";
    int port=argc>3?atoi(argv[3]):8899;
    ProcessState::initWithMmapSize((size_t)(1ULL<<20)); ProcessState::self()->startThreadPool();
    void* mv=dlopen("/system/lib/libmtkvoc.so",RTLD_NOW|RTLD_GLOBAL); if(!mv){printf("libmtkvoc: %s\n",dlerror());return 1;}
    Init=(int(*)(void*))dlsym(mv,"a_mtktvapi_voc_MI_VOC_Init"); Open=(int(*)(void*,void*))dlsym(mv,"a_mtktvapi_voc_MI_VOC_Open");
    Read=(int(*)(int,void*,void*))dlsym(mv,"a_mtktvapi_voc_MI_VOC_Read"); Close=(int(*)(int))dlsym(mv,"a_mtktvapi_voc_MI_VOC_Close"); DeInit=(int(*)())dlsym(mv,"a_mtktvapi_voc_MI_VOC_DeInit");
    void* vk=dlopen(voskPath,RTLD_NOW|RTLD_GLOBAL); if(!vk){printf("libvosk: %s\n",dlerror());return 2;}
    auto sl=(void(*)(int))dlsym(vk,"vosk_set_log_level"); if(sl)sl(-1);
    model_new=(void*(*)(const char*))dlsym(vk,"vosk_model_new"); rec_new=(void*(*)(void*,float))dlsym(vk,"vosk_recognizer_new");
    rec_accept=(int(*)(void*,const char*,int))dlsym(vk,"vosk_recognizer_accept_waveform"); rec_result=(const char*(*)(void*))dlsym(vk,"vosk_recognizer_result");
    rec_final=(const char*(*)(void*))dlsym(vk,"vosk_recognizer_final_result"); rec_free=(void(*)(void*))dlsym(vk,"vosk_recognizer_free");
    if(!Init||!Open||!Read||!model_new||!rec_new){printf("syms missing\n");return 3;}
    // optional: WebRTC noise-suppression + AGC
    void* wr=dlopen("/vendor/lib/libwebrtc_audio_preprocessing.so",RTLD_NOW|RTLD_GLOBAL);
    if(wr){
        Nsx_Create=(int(*)(void**))dlsym(wr,"WebRtcNsx_Create"); Nsx_Init=(int(*)(void*,uint32_t))dlsym(wr,"WebRtcNsx_Init");
        Nsx_set_policy=(int(*)(void*,int))dlsym(wr,"WebRtcNsx_set_policy");
        Nsx_Process=(void(*)(void*,const int16_t* const*,int,int16_t* const*))dlsym(wr,"WebRtcNsx_Process");
        Nsx_Free=(int(*)(void*))dlsym(wr,"WebRtcNsx_Free");
        Agc_Create=(int(*)(void**))dlsym(wr,"WebRtcAgc_Create"); Agc_Init=(int(*)(void*,int32_t,int32_t,int16_t,uint32_t))dlsym(wr,"WebRtcAgc_Init");
        Agc_set_config=(int(*)(void*,WebRtcAgcConfig))dlsym(wr,"WebRtcAgc_set_config");
        Agc_Process=(int(*)(void*,const int16_t* const*,size_t,size_t,int16_t* const*,int32_t,int32_t*,int16_t,uint8_t*))dlsym(wr,"WebRtcAgc_Process");
        Agc_Free=(int(*)(void*))dlsym(wr,"WebRtcAgc_Free");
        g_webrtc = Nsx_Create&&Nsx_Init&&Nsx_set_policy&&Nsx_Process&&Nsx_Free;
        printf("[webrtc preprocess: %s]\n", g_webrtc?"available":"symbols missing");
    } else printf("[webrtc preprocess: not found (%s)]\n", dlerror());

    printf("[loading model...]\n"); g_model=model_new(modelDir); if(!g_model){printf("model fail %s\n",modelDir);return 4;}
    load_settings(); printf("[model ready; saved gain=%d mode=%d cap=%d fixed=%d vmax=%d vsil=%d vth=%d]\n",
        g_gain,g_mode,g_capmode,g_fixedSecs,g_vadMax,g_vadSilMs,g_vadThresh);

    int srv=socket(AF_INET,SOCK_STREAM,0); int one=1; setsockopt(srv,SOL_SOCKET,SO_REUSEADDR,&one,sizeof(one));
    sockaddr_in a; memset(&a,0,sizeof(a)); a.sin_family=AF_INET; a.sin_addr.s_addr=inet_addr("127.0.0.1"); a.sin_port=htons(port);
    if(bind(srv,(sockaddr*)&a,sizeof(a))<0){printf("bind fail\n");return 5;} listen(srv,4);
    printf("[listening on 127.0.0.1:%d]\n",port);
    for(;;){
        int c=accept(srv,0,0); if(c<0)continue;
        char req[128]={0}; int r=read(c,req,sizeof(req)-1); if(r<=0){close(c);continue;}
        // SAVE gain mode capmode fixedSecs vadMax vadSilMs vadThresh : persist defaults for the REC path
        if(strncmp(req,"SAVE",4)==0){
            int g=g_gain,m=g_mode,cap=g_capmode,fx=g_fixedSecs,vm=g_vadMax,vs=g_vadSilMs,vt=g_vadThresh;
            sscanf(req+4,"%d %d %d %d %d %d %d",&g,&m,&cap,&fx,&vm,&vs,&vt); save_settings(g,m,cap,fx,vm,vs,vt);
            char ok[160]; int n=snprintf(ok,sizeof(ok),"OK gain=%d mode=%d cap=%d fixed=%d vmax=%d vsil=%d vth=%d\n",
                g_gain,g_mode,g_capmode,g_fixedSecs,g_vadMax,g_vadSilMs,g_vadThresh); writeAll(c,ok,n); close(c);
            printf("[SAVE -> g=%d m=%d cap=%d fx=%d vm=%d vs=%d vt=%d]\n",g_gain,g_mode,g_capmode,g_fixedSecs,g_vadMax,g_vadSilMs,g_vadThresh); continue;
        }
        int gain=8,secs=5,mode=0; bool vad=false; int silFrames=0, thMult=0;
        // REC : capture with SAVED gain/mode; capmode chooses VAD (endpointing) or fixed duration — the mic-button path
        if(strncmp(req,"REC",3)==0){
            gain=g_gain; mode=g_mode;
            if(g_capmode==1){ secs=g_fixedSecs; vad=false; }
            else { secs=g_vadMax; vad=true; silFrames=g_vadSilMs/16; thMult=g_vadThresh; }
        } else sscanf(req,"%d %d %d",&gain,&secs,&mode);
        if(gain<1)gain=1; if(gain>200)gain=200; if(secs<1)secs=1; if(secs>15)secs=15; if(mode<0)mode=0; if(mode>2)mode=2;
        int lvl=0; std::vector<int16_t> pcm; std::string txt=doRecognize(gain,secs,mode,vad,silFrames,thMult,&lvl,pcm);
        size_t pbytes=pcm.size()*2;
        char hdr[1024]; int m=snprintf(hdr,sizeof(hdr),"LEVEL %d\nTEXT %s\nPCM %zu\n",lvl,txt.c_str(),pbytes);
        writeAll(c,hdr,m); if(pbytes) writeAll(c,pcm.data(),pbytes); close(c);
        printf("[req gain=%d secs=%d mode=%d -> level=%d pcm=%zuB text='%s']\n",gain,secs,mode,lvl,pbytes,txt.c_str());
    }
}
