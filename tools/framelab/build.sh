#!/bin/bash
# Keep the upstream graph, Q8 weights, input and scalar reference, adapting only the API level.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p build
src=../../source/framelab/native
ndk=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK directory}
(cd "$src"; sha256sum -c - <<'SUM'
d16a150eebbadf193cfc8fc8e14657c3346e70acd65b60006145a29a72f81968  sr_model.h
717f868c01feb42192cd9d80f2ad4396754244c81a545d3852674372399cb281  sr.h
SUM
)
{
sed -n '2,32p;49,120p' "$src/sr.h"
cat <<'CPP'
struct Probe {
    ANeuralNetworksModel* nn=nullptr;
    ANeuralNetworksCompilation* comp=nullptr;
    ANeuralNetworksExecution* exec=nullptr;
    uint8_t *in=nullptr,*out=nullptr;
CPP
sed -n '167,180p' "$src/sr.h"
cat <<'CPP'
void run(int W,int H,const srmodel::Model& model,int reps) {
    auto L=layers(model,Q8_TENSOR);
    size_t inBytes=W*H,outBytes=4*inBytes;
    auto t=nowMs();
CPP
sed -n '183,186p;189p;191,193p;201,202p;207s/y=q8?\(.*a.outZero)\):operand.*/y=\1;/p;208,210p;212p;214p;225s/createForDevices(nn,\&d,1/create(nn/p;226p;229p;233,237p;241p' "$src/sr.h"
cat sr28.inc
} | "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi28-clang++" -std=c++17 -O3 -static-libstdc++ -I"$src" -x c++ - -o build/sr28 -lneuralnetworks -landroid
