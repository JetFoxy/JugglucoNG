#!/usr/bin/env python3
"""Exercise the production watch Clone lane preparation and native commit proof."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
CPP = ROOT / "Common/src/main/cpp"
source = (CPP / "sensoren.hpp").read_text()
start = source.index("  int prepareWearCloneLane(")
method = source[start:source.index("\n  // An authenticated watch source", start)]
roster_start = source.index("  bool sendWearCloneRoster(")
roster = source[roster_start:source.index("\n  int update(", roster_start)]
receiver = (CPP / "net/getcommand.cpp").read_text()
curve = (CPP / "curve/appcurve.cpp").read_text()
sensor_record = source[source.index("struct sensor {"):source.index("extern void sendstartsensors")]
receive_record = source[source.index("  int mergeWearCloneRosterRecord("):source.index("  // Existing Clone framing")]
path_lookup = receiver[receiver.index("static std::string extractMirrorSensorSerial("):receiver.index("static std::string mirrorSensorSerialForPath(")]
receive_roster = receiver[receiver.index("static bool mergeWearCloneRoster("):receiver.index("static bool savefileonce(", receiver.index("static bool mergeWearCloneRoster("))]
refresh_path = receiver[receiver.index("static bool refreshMirrorReceivedStream("):receiver.index("static void mirrorSyncRecentSensorForPath(")]
completion = curve[curve.index("void processglucosevalue(int sendindex, int newstart) {"):]
completion = completion[:completion.index("\n}") + 2]
fixture = r'''
#include <algorithm>
#include <cassert>
#include <cstring>
#include <ctime>
#include <functional>
#include <map>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include "wearclonesource.hpp"
#include "net/comtypes.hpp"
using crypt_t = int;
using sensorname_t = char[17];
constexpr int sensornamelen = 16, stdMaxDaysSI = 15, maxSIhours = 360;
constexpr uint16_t LISTEND = 0xFFFF;
constexpr uint8_t sensorFinished = 1, sensorRemovedByUser = 2;
#define LOGGER(...) do {} while(0)
#define logprint(...) do {} while(0)
'''+sensor_record+r'''
static_assert(sizeof(sensor) == 32);
struct Host {
    bool wearos = false, hasname = true, receive = false, pass = true;
    std::string name = "WCS-0123456789a";
    bool receivedatafrom() const { return receive; }
    bool haspass() const { return pass; }
    const char *getname() const { return name.c_str(); }
};
struct ScanData { uint32_t t; int value = 100; bool valid() const { return value > 0; } };
struct subdata { const senddata_t *data; int offset, datalen; };

struct SensorGlucoseData {
    ScanData scan{42};
    int back = -1;
    void backstream(int start) {back = start;}
    bool refreshMirrorPollStorage() const {return true;}
    WearCloneCommitProof committed;
    bool shareable = true;
    bool canShareWearCloneReadOnly() const { return shareable; }
    const ScanData *lastValidStream() const { return &scan; }
    int wearCloneCommitSource(uint32_t t) const { return committed.source(t); }
};
static std::string profile = "old";
static long long accepted = 42;
static int expectedSource = 1;
bool javaMaySendWearCloneLane(const char *, long long time, int source) { return time == accepted && source == expectedSource; }
std::string javaExportCalibrationProfile(const char *) { return profile; }
struct Connect {
    int writes = 0;
    std::vector<int> rosterOffsets;
    std::vector<int> rosterIds;
    int32_t rosterLast = -1;
    bool corrupt = false;
    bool receiveRoster(const std::vector<subdata> &parts);
    bool senddata(crypt_t *, const std::vector<subdata> &parts, std::string_view path) {
        assert(path == "sensors/sensors.dat");
        rosterOffsets.clear(); rosterIds.clear();
        for (auto &part : parts) {
            rosterOffsets.push_back(part.offset);
            if (part.offset == 0) rosterLast = *reinterpret_cast<const int32_t *>(part.data);
            else {
                const auto &record = *reinterpret_cast<const sensor *>(part.data);
                assert(record.next == 0 && record.prev == 0);
                rosterIds.push_back(record.starttime);
            }
        }
        return receiveRoster(parts);
    }
    bool ok = true;
    std::function<void()> after;
    bool pushMirrorCalibrationProfile(crypt_t *, const std::string &path,
                                      const std::string &json) {
        assert(path == "mirror/calibration/sensor.json");
        assert(json == profile);
        ++writes;
        if (after) after();
        return ok;
    }
};
struct Sensoren {
    struct Info {int32_t last, current;};
    Info header;
    std::vector<sensor> records;
    std::map<std::string, SensorGlucoseData> histories;
    mutable std::recursive_mutex rosterMutex;
    int maxhist = 4;
    Sensoren(std::vector<sensor> r) : header{int32_t(r.size())-1, r.empty() ? -1 : 0}, records(std::move(r)) {}
    Info *infoblockptr() {return &header;}
    int last() const {return header.last;}
    void sensorlistmap() {records.resize(last()+1);}
    sensor *sensorlist() {return records.data();}
    sensor *getsensor(int i) {return &records.at(i);}
    int getmaxhistory() {return maxhist;}
    void setmaxhistory(int next) {
        const std::lock_guard<std::recursive_mutex> lock(rosterMutex);
        if (next > maxhist) maxhist = next;
    }
    void setindices() {}
    int sensorindex(std::string_view name) {
        for (int i=0; i<=last(); ++i) if (records[i].fullname()==name) return i;
        return -1;
    }
    void terminal(std::string name, time_t time) {histories[name].scan.t = static_cast<uint32_t>(time);}
    SensorGlucoseData *getSensorData(int i) {
        assert(i>=0 && i<=last());
        auto it=histories.find(std::string(records[i].fullname()));
        return it==histories.end() ? nullptr : &it->second;
    }
    static constexpr std::string_view sensorfile = "sensors/sensors.dat";
    const char *shortsensorname_chars(int) { return "sensor"; }
'''
main = r'''
};
struct Backup {void resensordata(int) {}} backupObject;
Backup *backup=&backupObject;
Sensoren *sensors=nullptr;
constexpr int maxbluetoothage=300;
std::vector<std::string> synced;
int rosterPublished=0, expectedRosterPublication=0;
void javaMirrorRosterPublished() {++rosterPublished;}
void javaMirrorSyncSensor(const char *id, bool full, int transport, const char *identity) {
    assert(full && transport==1 && std::string_view(identity)=="wear-source:WCS-0123456789a");
    assert(rosterPublished == expectedRosterPublication);
    synced.emplace_back(id);
}
'''+completion+path_lookup+refresh_path+receive_roster+r'''
bool Connect::receiveRoster(const std::vector<subdata> &parts) {
    if (!sensors) return true;
    std::vector<uint8_t> header(sizeof(fileonce_t)+parts.size()*sizeof(datel));
    auto *frame=reinterpret_cast<fileonce_t *>(header.data());
    frame->nr=parts.size();
    std::vector<uint8_t> payload;
    for (size_t i=0; i<parts.size(); ++i) {
        frame->gegs[i]={parts[i].offset,parts[i].datalen};
        payload.insert(payload.end(), parts[i].data, parts[i].data+parts[i].datalen);
    }
    if (corrupt) ++frame->gegs[1].off;
    const int before=rosterPublished;
    expectedRosterPublication=before+1;
    const bool ok=mergeWearCloneRoster(frame,payload.data(),1,"wear-source:WCS-0123456789a");
    assert(rosterPublished==before+(ok?1:0));
    return ok;
}
sensor record(const char *name,int finished=0,uint32_t start=1700000000) {
    sensor result{};
    std::strncpy(result.name,name,sizeof(result.name)-1);
    result.finished=finished;
    result.present=1;
    result.starttime=start;
    result.next = 9; result.prev = 8;
    return result;
}
void testReceiver() {
    Connect conn;
    Sensoren watch({record("WATCH-LANE",sensorFinished),record("NOT-SHARED"),record("SECOND-WATCH")});
    Sensoren phone({record("LOCAL-LANE",sensorFinished),record("WATCH-LANE",sensorFinished),record("OTHER-LANE")});
    sensors=&phone;
    phone.terminal("WATCH-LANE",time(nullptr));
    phone.terminal("LOCAL-LANE",time(nullptr));
    int cursor=0;
    assert(mirrorLocalSensorIndex("sensors/WATCH-LANE/info.dat",0,false)==0);
    // WCS resolves receiver identity; ordinary Clone uses sender index.
    const int local=mirrorLocalSensorIndex("sensors/WATCH-LANE/info.dat",0,true);
    assert(local==1);
    assert(refreshMirrorReceivedStream(local));
    processglucosevalue(local,3);
    assert(phone.records[0].finished==sensorFinished && phone.records[1].finished==0);
    assert(phone.histories.at("WATCH-LANE").back==3 && phone.histories.at("LOCAL-LANE").back==-1);
    // Preserve receiver selection, roster slots and live state.
    assert(watch.sendWearCloneRoster(nullptr,&conn,{0},cursor));
    assert(phone.last()==2 && phone.header.current==0 && phone.records[0].fullname()=="LOCAL-LANE");
    assert(phone.records[1].finished==0 && phone.records[2].fullname()=="OTHER-LANE");
    assert((synced==std::vector<std::string>{"WATCH-LANE"}));
    phone.records[1].markRemovedByUser();
    processglucosevalue(local,3);
    assert(watch.sendWearCloneRoster(nullptr,&conn,{0},cursor));
    assert(phone.records[1].wasRemovedByUser());
    assert(mirrorLocalSensorIndex("sensors/SECOND-WATCH/info.dat",2,true)==-1);
    phone.terminal("SECOND-WATCH",time(nullptr));
    assert(watch.sendWearCloneRoster(nullptr,&conn,{2},cursor));
    assert(phone.last()==3 && phone.records[3].fullname()=="SECOND-WATCH" && phone.records[3].finished==0);
    assert(mirrorLocalSensorIndex("sensors/SECOND-WATCH/info.dat",2,true)==3);
    assert(phone.records[2].fullname()=="OTHER-LANE" && phone.header.current==0);
    assert(watch.sendWearCloneRoster(nullptr,&conn,{2},cursor));
    assert(phone.last()==3); // no duplicate slot from a retry
    Sensoren empty({}); sensors=&empty; cursor=0;
    empty.terminal("WATCH-LANE",time(nullptr)-10000);
    assert(watch.sendWearCloneRoster(nullptr,&conn,{0,2},cursor));
    assert(empty.last()==1 && empty.records[0].finished==sensorFinished && empty.records[1].finished==sensorFinished);
    assert(empty.header.current==-1);
    Sensoren intact({record("LOCAL-LANE")}); sensors=&intact; cursor=0; conn.corrupt=true;
    assert(!watch.sendWearCloneRoster(nullptr,&conn,{0,2},cursor));
    assert(intact.last()==0 && intact.records[0].fullname()=="LOCAL-LANE");
    // Concurrent watch roster merge and local addsensor share rosterMutex.
    Sensoren shared({record("BASE-LANE")});
    std::thread watchAdder([&] {
        for (int i = 0; i < 64; ++i) {
            std::string name = "WATCH-" + std::to_string(i);
            int idx = shared.mergeWearCloneRosterRecord(record(name.c_str()));
            assert(idx > 0);
        }
    });
    std::thread localAdder([&] {
        for (int i = 0; i < 64; ++i) {
            const std::lock_guard<std::recursive_mutex> lock(shared.rosterMutex);
            int idx = ++shared.infoblockptr()->last;
            shared.sensorlistmap();
            if (idx >= shared.getmaxhistory()) shared.setmaxhistory((idx + 1) * 2);
            std::string name = "LOCAL-" + std::to_string(i);
            shared.sensorlist()[idx] = record(name.c_str());
        }
    });
    watchAdder.join();
    localAdder.join();
    assert(shared.last() == 128);
    for (int i = 0; i < 64; ++i) {
        assert(shared.sensorindex("WATCH-" + std::to_string(i)) > 0);
        assert(shared.sensorindex("LOCAL-" + std::to_string(i)) > 0);
    }
}

int main() {
    Host host;
    assert(isWearCloneSourceHost(host));
    host.wearos = true; assert(!isWearCloneSourceHost(host)); host.wearos = false;
    host.receive = true; assert(!isWearCloneSourceHost(host)); host.receive = false;
    host.pass = false; assert(!isWearCloneSourceHost(host)); host.pass = true;
    host.name = "WCS-0123456789!"; assert(!isWearCloneSourceHost(host));
    SensorGlucoseData lane, second;
    Connect connection;
    Sensoren sender({record("FIRST",0,11),record("SECOND",0,22),record("THIRD",0,33),record("FOURTH",0,44)});
    auto prepare = [&](SensorGlucoseData &sensor) {
        return sender.prepareWearCloneLane(nullptr, &connection, 0, &sensor);
    };
    // Marking ownership before the native write is insufficient.
    assert(prepare(lane) == 2 && connection.writes == 0);
    lane.committed.note(42, true);
    assert(prepare(lane) == 1 && connection.writes == 1);
    // Secondary or unrelated peer lane does not inherit the first lane proof.
    assert(prepare(second) == 2 && connection.writes == 1);
    // A peer row at the exact same time cannot replace the local commit proof.
    lane.committed.note(42, false);
    assert(prepare(lane) == 2 && connection.writes == 1);
    lane.committed.note(42, true);
    connection.after = [] { accepted = -1; };
    assert(prepare(lane) == 2 && connection.writes == 2);
    accepted = 42;
    connection.after = [] { profile = "new"; };
    assert(prepare(lane) == 2 && connection.writes == 3);
    connection.after = {};
    std::string exactProfile;
    assert(sender.prepareWearCloneLane(nullptr, &connection, 0, &lane, &exactProfile) == 1 &&
           connection.writes == 4);
    assert(exactProfile == "new");
    profile = "changed";
    assert(!sender.wearCloneLaneStillAllowed(0, &lane, exactProfile));
    profile = "new";
    connection.ok = false;
    assert(prepare(lane) == 0 && connection.writes == 5);
    connection.ok = true; profile = "";
    assert(prepare(lane) == 2 && connection.writes == 5);
    // Relay is not a local commit. It must match the independent companion
    // receipt; losing that exact receipt blocks the already-stored lane.
    profile = "new"; lane.committed.noteCompanion(42);
    assert(!lane.committed.matches(42) && lane.committed.source(42) == 2);
    assert(prepare(lane) == 2 && connection.writes == 5);
    expectedSource = 2;
    assert(prepare(lane) == 1 && connection.writes == 6);
    lane.committed.note(42, true);
    assert(prepare(lane) == 2 && connection.writes == 6);
    expectedSource = 1;
    // A native Dexcom identity contains its pairing material. Even a fresh
    // locally committed lane cannot emit a profile or reach the roster.
    second.shareable = false;
    second.committed.note(42, true);
    assert(prepare(second) == 2 && connection.writes == 6);
    assert(!sender.wearCloneLaneStillAllowed(0, &second, profile));
    int rosterCursor = 0;
    assert(sender.sendWearCloneRoster(nullptr, &connection, {0, 3}, rosterCursor));
    assert((connection.rosterIds == std::vector<int>{11, 44}));
    assert((connection.rosterOffsets == std::vector<int>{0, sizeof(sensor), 4*sizeof(sensor)}));
    assert(rosterCursor == 4 && connection.rosterLast == 3);
    // A formerly skipped lower slot is not lost behind the overall cursor.
    assert(sender.sendWearCloneRoster(nullptr, &connection, {1}, rosterCursor));
    assert((connection.rosterIds == std::vector<int>{22}));
    assert(rosterCursor == 4 && connection.rosterLast == 3);
    // Exact native row copy does not accidentally include a subsequent peer append.
    ScanData source[] = {{40, 100}, {42, 110}, {43, 333}};
    int raw[] = {99, 109, 333};
    uint16_t temps[] = {310, 311, 399};
    WearClonePollSnapshot<ScanData, int> snap;
    lane.committed.note(42, true);
    assert(snap.capture(source, raw, temps, 0, 2, [&](uint32_t t) { return lane.committed.matches(t); }));
    source[1].value = 177; raw[1] = 176; temps[1] = 390;
    assert(snap.terminal == 42 && snap.polls.size() == 2 && snap.polls[1].value == 110);
    assert(snap.raw[1] == 109 && snap.temperatures[1] == 311);
    WearClonePollSnapshot<ScanData, int> rejected;
    assert(!rejected.capture(source, raw, temps, 0, 3, [&](uint32_t t) { return lane.committed.matches(t); }));
    testReceiver();
}
'''
with tempfile.TemporaryDirectory() as temp:
    src = Path(temp) / "source.cpp"
    out = Path(temp) / "source"
    src.write_text(fixture + method + receive_record + roster + main)
    subprocess.run([os.environ.get("CXX", "c++"), "-std=c++20", "-DWEAROS",
                    "-I", str(CPP), str(src), "-o", str(out)], check=True)
    subprocess.run([str(out)], check=True)
print("Wear Clone host role, exact commit, handback, calibration, sparse roster and immutable capture; receiver exact identity, tombstones, roster-before/after-stream and sparse coexistence checks passed")
