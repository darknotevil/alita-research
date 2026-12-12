#include <stdio.h>
#include <string.h>
#include <dlfcn.h>
#include <dirent.h>
// Load the whole MStar "second world" from the glibc dir (except hardware drivers libdrv*,
// keeping libdrvIPAUTH), multiple passes so interdeps resolve. No BeClear init is called.
static int skip(const char* n){
  if(strncmp(n,"lib",3)!=0) return 1;
  if(!strstr(n,".so")) return 1;
  if(strncmp(n,"libdrv",6)==0 && strcmp(n,"libdrvIPAUTH.so")!=0) return 1; // skip HW drivers
  if(strstr(n,"SegFault")||strstr(n,"BrokenLocale")||strstr(n,"libasan")||strstr(n,"libubsan")||strstr(n,"libtsan")) return 1;
  return 0;
}
int main(){
  const char* G="/mnt/vendor/tvservice/glibc/";
  char names[512][64]; int nn=0;
  DIR* d=opendir(G); struct dirent* e;
  while(d && (e=readdir(d)) && nn<512){ if(!skip(e->d_name)){ strncpy(names[nn],e->d_name,63); names[nn][63]=0; nn++; } }
  if(d) closedir(d);
  printf("[found %d candidate libs]\n", nn);
  int loaded=0;
  for(int pass=0; pass<4; pass++){
    int newly=0;
    for(int i=0;i<nn;i++){
      if(names[i][0]==0) continue;
      char p[320]; snprintf(p,sizeof(p),"%s%s",G,names[i]);
      void* h=dlopen(p, RTLD_NOW|RTLD_GLOBAL);
      if(h){ names[i][0]=0; loaded++; newly++; }
    }
    printf("[pass %d: +%d loaded, total %d/%d]\n", pass, newly, loaded, nn);
    if(newly==0) break;
  }
  // report still-unloaded (the true blockers)
  for(int i=0;i<nn;i++) if(names[i][0]) printf("  UNLOADED: %s\n", names[i]);
  // now check BeClear symbols
  void* vp=dlopen("/mnt/vendor/tvservice/glibc/libvoc_preprocess.so", RTLD_NOW|RTLD_GLOBAL);
  printf("libvoc_preprocess: %p %s\n", vp, vp?"OK":dlerror());
  if(vp){ const char* s[]={"Voc_Preprocess_init","Voc_Preprocess_set_param","Voc_Preprocess_routine","Voc_Preprocess_destroy"};
    for(int i=0;i<4;i++) printf("  %-26s = %p\n", s[i], dlsym(vp,s[i])); }
  printf("[probe2 done - no BeClear init called]\n");
  return 0;
}
