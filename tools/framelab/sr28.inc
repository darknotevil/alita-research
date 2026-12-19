    if(!mem)throw std::runtime_error("shared I/O");
    printf("%s %dx%d compile_ms=%.2f\n",model.name,W,H,nowMs()-t);
    testPattern(in,W,H);
    std::vector<double> times;
    for(int i=0;i<=reps;i++) {
        memset(out,0,outBytes);
        in[0]=uint8_t(i);
        t=nowMs();
        check(ANeuralNetworksExecution_create(comp,&exec),"execution");
        check(ANeuralNetworksExecution_setInputFromMemory(exec,0,nullptr,inMem,0,inBytes),"input");
        check(ANeuralNetworksExecution_setOutputFromMemory(exec,0,nullptr,outMem,0,outBytes),"output");
        ANeuralNetworksEvent* ev=nullptr;
        check(ANeuralNetworksExecution_startCompute(exec,&ev),"start");
        check(ANeuralNetworksEvent_wait(ev),"wait");
        ANeuralNetworksEvent_free(ev);
        ANeuralNetworksExecution_free(exec);
        double ms=nowMs()-t;
        if(!i)printf("warmup_ms=%.2f\n",ms);
        else times.push_back(ms);
    }
    std::sort(times.begin(),times.end());
    int worst=0,total=0,n=0,exact=0;
    for(int i=0;i<64;i++){
        int x=(37*i+9)%W,y=(79*i+31)%H,ref[4];
        reference(L,Q8_TENSOR,in,W,H,x,y,ref);
        for(int k=0;k<4;k++){
            int diff=abs(int(out[4*(y*W+x)+k])-ref[k]);
            worst=std::max(worst,diff);total+=diff;n++;exact+=diff==0;
        }
    }
    printf("runs=%d min_ms=%.3f median_ms=%.3f max_ms=%.3f exact=%d/%d mae=%.4f worst=%d\n",
       reps,times.front(),times[reps/2],times.back(),exact,n,double(total)/n,worst);
    ANeuralNetworksCompilation_free(comp);
    ANeuralNetworksModel_free(nn);
    ANeuralNetworksMemory_free(inMem); ANeuralNetworksMemory_free(outMem);
    munmap(in,inBytes); munmap(out,outBytes);close(inFd);close(outFd);
}
};
}
int main(int argc,char **argv){
    setbuf(stdout,nullptr);
    if(argc!=5)return 2;
    int w=atoi(argv[1]),h=atoi(argv[2]),c=atoi(argv[3]),n=atoi(argv[4]);
    if(w<32||w>1920||h<32||h>1080||(c!=8&&c!=16)||n<1||n>101)return 2;
    try{sr::Probe().run(w,h,c==8?srmodel::sr8:srmodel::sr16,n);}
    catch(const std::exception& e){fprintf(stderr,"%s\n",e.what());return 1;}
}
