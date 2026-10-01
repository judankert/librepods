#!/usr/bin/env python3
"""Compile and exercise the actual SDP-hook function, including a failing baseline."""
from pathlib import Path
import subprocess
repo=Path(__file__).resolve().parents[4]
source=repo/'android/app/src/main/cpp/l2c_fcr_hook.cpp'
header_dir=source.parent
output=repo/'verification/native-hook';output.mkdir(parents=True,exist_ok=True)
harness='#include <atomic>\n#include <initializer_list>\n#include <cstring>\n#include <cstdio>\n#include "l2c_fcr_hook.h"\nstatic std::atomic<bool> enableSdpHook(false);\nstatic tBTA_STATUS (*original_BTA_DmSetLocalDiRecord)(tSDP_DI_RECORD*,uint32_t*) = nullptr;\nstatic void logMessage(const char*,...) {}\n#define LOGI(...) logMessage(__VA_ARGS__)\n#define LOGE(...) logMessage(__VA_ARGS__)\n// INSERT_ACTUAL_PRODUCTION_FUNCTION\nstatic int calls=0;\nstatic tSDP_DI_RECORD captured{};\nstatic bool sawNull=false;\nstatic tSDP_DI_RECORD* received=nullptr;\nstatic tBTA_STATUS original(tSDP_DI_RECORD* record,uint32_t* handle) {\n    ++calls; received=record; sawNull=record==nullptr;\n    if(record)captured=*record;\n    if(handle)*handle=0x1234;\n    return BTA_PENDING;\n}\n#define CHECK(condition) do { if(!(condition)) { std::fprintf(stderr,"FAIL line %d: %s\\n",__LINE__,#condition); return 1; } } while(0)\nint main() {\n    int cases=0;\n    for(bool enabled : {false,true}) {\n        enableSdpHook.store(enabled);original_BTA_DmSetLocalDiRecord=original;\n        tSDP_DI_RECORD record{};record.vendor=0x1234;record.vendor_id_source=2;record.product=88;record.version=99;record.primary_record=true;\n        std::strcpy(record.service_description,"original caller record");\n        unsigned char before[sizeof(record)];std::memcpy(before,&record,sizeof(record));\n        uint32_t handle=0;calls=0;\n        CHECK(fake_BTA_DmSetLocalDiRecord(&record,&handle)==BTA_PENDING);\n        CHECK(calls==1 && handle==0x1234);\n        CHECK(std::memcmp(before,&record,sizeof(record))==0);\n        CHECK(captured.vendor==(enabled?0x004C:0x1234));\n        CHECK(captured.vendor_id_source==(enabled?1:2));\n        CHECK(captured.product==88 && captured.version==99 && captured.primary_record);\n        CHECK(std::strcmp(captured.service_description,"original caller record")==0);\n        CHECK(enabled ? received!=&record : received==&record);++cases;\n        calls=0;handle=0;\n        CHECK(fake_BTA_DmSetLocalDiRecord(nullptr,&handle)==BTA_PENDING);\n        CHECK(calls==1 && sawNull && handle==0x1234);++cases;\n        original_BTA_DmSetLocalDiRecord=nullptr;calls=0;\n        CHECK(fake_BTA_DmSetLocalDiRecord(&record,&handle)==BTA_FAILURE);\n        CHECK(calls==0 && std::memcmp(before,&record,sizeof(record))==0);++cases;\n    }\n    std::printf("%d native vendor-hook cases passed\\n",cases);\n}\n'

def extract(text):
    start=text.index('tBTA_STATUS fake_BTA_DmSetLocalDiRecord(')
    end=text.index('\nstatic bool decompressXZ',start)
    return text[start:end]

def exercise(label,text):
    cpp=output/(label+'.cpp');binary=output/label
    cpp.write_text(harness.replace('// INSERT_ACTUAL_PRODUCTION_FUNCTION',extract(text)))
    subprocess.run(['g++','-std=c++17','-Wall','-Wextra','-Werror','-I',str(header_dir),str(cpp),'-o',str(binary)],check=True)
    result=subprocess.run([str(binary)],capture_output=True,text=True)
    (output/(label+'.txt')).write_text(result.stdout+result.stderr)
    print(label,result.returncode,result.stdout.strip(),result.stderr.strip())
    return result.returncode
baseline=subprocess.run(['git','-C',str(repo),'show','e421e79225c4013c81bc3d86d29840d971d7dfea:android/app/src/main/cpp/l2c_fcr_hook.cpp'],check=True,capture_output=True,text=True).stdout
assert exercise('baseline',baseline)!=0,'Regression must fail against pre-patch function'
assert exercise('fixed',source.read_text())==0
