#!/usr/bin/env python3
"""Exercise production stable poll mappings against real externally growing files."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT=Path(__file__).resolve().parents[1]
CPP=ROOT/"Common/src/main/cpp"
sensor=(CPP/"SensorGlucoseData.hpp").read_text()
receiver=(CPP/"net/getcommand.cpp").read_text()

def take(text,start,end):
    start=text.index(start)
    return text[start:text.index(end,start)]

scan=take(sensor,"struct ScanData {","struct CurData {")
refresh=take(sensor,"  bool refreshMirrorPollStorage() {","  int streamingIsEnabled() const {")
count=take(sensor,"  int pollcount() const {","  std::array<uint16_t, 16> &gettrendsbuf")
terminal=take(sensor,"  const ScanData *lastValidStream() const {","  const ScanData *getscan(")
route=take(receiver,"static bool refreshMirrorReceivedStream(","static void mirrorSyncRecentSensorForPath(")
# Refresh before reading the terminal or queuing its sync.
completion=take(receiver,"if((gegs->dowith&streamupdatebit)==streamupdatebit)","if((gegs->dowith&starthistoryupdate)")
assert completion.index("refreshMirrorReceivedStream(localIndex)") < completion.index("processglucosevalue(localIndex") < completion.index("mirrorSyncRecentSensorForPath(namesv, localIndex")
fixture=r'''
#include <cassert>
#include <iostream>
#include <mutex>
#include <thread>
#define NOLOGS_H
#define LOGAR(...) do {} while(0)
#include "inout.hpp"
using std::isnan;
constexpr int maxminutes=46*24*60;
constexpr float convfactordL=18;
float gconvert(float x) {return x;}
'''+scan+r'''
static_assert(sizeof(ScanData)==20 && sizeof(RawData)==2);
struct ExposedAlignment : Mmap<ScanData> {using Mmap<ScanData>::roundMappingPages;};
struct Info {uint32_t pollcount=21600;};
struct SensorGlucoseData {
    std::string sensordir;
    Info info;
    Mmap<ScanData> polls;
    Mmap<RawData> rawpolls;
    Mmap<uint16_t> temppolls;
    SensorGlucoseData(std::string_view dir,size_t reserve=maxminutes):sensordir(std::string(dir)+"/"),
        polls(sensordir,"polls.dat",21600,reserve),rawpolls(sensordir,"rawpolls.dat",21600,reserve),
        temppolls(sensordir,"temppolls.dat",21600,reserve){}
    const Info *getinfo() const {return &info;}
    static std::recursive_mutex &pollWriteMutex(){static std::recursive_mutex lock;return lock;}
'''+refresh+count+terminal+r'''
};
struct Sensoren {SensorGlucoseData *local; SensorGlucoseData *getSensorData(int i){return i==0?local:nullptr;}};
Sensoren *sensors=nullptr;
'''+route+r'''
template<class T> void writeSlot(std::string_view dir,std::string_view leaf,size_t slot,T value){
    const int fd=open(pathconcat(dir,"/",leaf),O_RDWR|O_CREAT,0600);assert(fd>=0);
    assert(pwrite(fd,&value,sizeof(value),slot*sizeof(value))==sizeof(value));close(fd);
}
size_t fileSize(std::string_view dir,std::string_view leaf){struct stat st{};assert(stat(pathconcat(dir,"/",leaf),&st)==0);return st.st_size;}
void writePoll(std::string_view dir,int slot,uint32_t time){writeSlot(dir,"polls.dat",slot,ScanData{time,slot,110,1,0});}
void writeAux(std::string_view dir,int slot){writeSlot(dir,"rawpolls.dat",slot,RawData{45});writeSlot(dir,"temppolls.dat",slot,uint16_t(300));}
int main(int argc,char **argv){
    const std::string dir=argv[1];const uint32_t first=1800000000,second=first+180,third=second+180;
    const size_t page=sysconf(_SC_PAGESIZE);
    assert(ExposedAlignment::roundMappingPages(21600*20,4096)==434176);
    assert(ExposedAlignment::roundMappingPages(21600*20,16384)==442368);
    assert(ExposedAlignment::roundMappingPages(34440*20,4096)==692224);
    assert(ExposedAlignment::roundMappingPages(34440*20,16384)==688128+16384);
    SensorGlucoseData hist(dir);
    Sensoren roster{&hist};sensors=&roster;
    // Reservation must not enlarge the three physical files.
    assert(fileSize(dir,"polls.dat")==21600*sizeof(ScanData));
    assert(fileSize(dir,"rawpolls.dat")==21600*sizeof(RawData));
    assert(fileSize(dir,"temppolls.dat")==21600*sizeof(uint16_t));
    assert(hist.pollStorageCapacity()==21600);
    writePoll(dir,21599,first);writeAux(dir,21599);
    const auto *held=hist.lastValidStream();const auto *heldRaw=hist.rawpolls.data();const auto *heldTemp=hist.temppolls.data();
    assert(held && held->t==first);
    // Do not publish until raw and temperature contain the range.
    writePoll(dir,34439,second);hist.info.pollcount=34440;
    assert(!refreshMirrorReceivedStream(0));assert(hist.pollcount()==21600 && hist.lastValidStream()->t==first);
    writeAux(dir,34439);
    assert(refreshMirrorReceivedStream(0));assert(hist.pollcount()==34440);
    assert(hist.lastValidStream()->t==second && hist.lastValidStream()->id==34439);
    assert(hist.rawpolls.data()[34439].raw==45 && hist.temppolls.data()[34439]==300);
    assert(held==hist.polls.data()+21599 && held->t==first);
    assert(heldRaw==hist.rawpolls.data() && heldTemp==hist.temppolls.data());
    // Verify old pointers while another sample grows the same maps.
    std::atomic<bool> stop=false;
    std::thread reader([&]{while(!stop.load())assert(held->t==first && held==hist.polls.data()+21599);});
    const int next=34439+page/sizeof(uint16_t)+1;
    assert(next<maxminutes);
    writePoll(dir,next,third);writeAux(dir,next);hist.info.pollcount=next+1;
    assert(refreshMirrorReceivedStream(0) && hist.pollcount()==next+1 && hist.lastValidStream()->t==third);
    stop.store(true);reader.join();
    assert(heldRaw==hist.rawpolls.data() && heldTemp==hist.temppolls.data() && held->t==first);
    const size_t backed=hist.pollStorageCapacity();hist.info.pollcount=maxminutes+100;
    assert(!refreshMirrorReceivedStream(0) && hist.pollStorageCapacity()==backed);
    const std::string raw=dir+"/rawpolls.dat";assert(rename(raw.c_str(),(dir+"/oldraw.dat").c_str())==0);
    const int later=next+10;writePoll(dir,later,third+180);writeAux(dir,later);hist.info.pollcount=later+1;
    assert(!refreshMirrorReceivedStream(0) && hist.pollStorageCapacity()==backed);
    assert(held->t==first && heldRaw[34439].raw==45);
    // No-reservation mappings retain the old behavior safely.
    const std::string fixedDir=dir+"/fixed";assert(mkdir(fixedDir.c_str(),0700)==0);
    SensorGlucoseData fixed(fixedDir,0);writePoll(fixedDir,34439,second);writeAux(fixedDir,34439);fixed.info.pollcount=34440;
    assert(!fixed.refreshMirrorPollStorage() && fixed.pollStorageCapacity()==21600);
    std::cout<<"Stable external Clone poll growth 21600 -> 34440 -> "<<next+1<<" on "<<page<<"-byte pages; old pointers, incomplete writes, replacement inode and fixed fallback checked\\n";
}
'''
with tempfile.TemporaryDirectory() as temp:
    src=Path(temp)/"growth.cpp";out=Path(temp)/"growth"
    src.write_text(fixture)
    subprocess.run([os.environ.get("CXX","c++"),"-std=c++20","-pthread","-I",str(CPP),str(src),"-o",str(out)],check=True)
    subprocess.run([str(out),temp],check=True)
