#!/usr/bin/env python3
"""Exercise the actual credential-safe info.dat metadata methods and wire record."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
cpp = root / 'Common/src/main/cpp'
source = (cpp / 'SensorGlucoseData.hpp').read_text()
methods = source[source.index('  bool supportsManagedPresentationLifecycle('):source.index('  bool hasTemporaryStreamOrigin() const {')]
jni = (cpp / 'g.cpp').read_text()
placeholder = jni[jni.index('extern "C" JNIEXPORT jboolean JNICALL fromjava(isManagedMirrorPlaceholder)'):jni.index('// Only exact native names: a short alias may match several physical sensors.')]
harness = r'''
#include "managedpresentationlifecycle.hpp"
#include <cassert>
#include <cstddef>
#include <cstring>
#include <mutex>
struct Sensor {
    struct Info {
        uint32_t starttime = 100;
        uint16_t wearduration2 = 42;
        uint8_t family = 0;
        uint32_t siIdlen = 0;
        bool haskAuth = false;
        char8_t reservedS[77]{};
        unsigned managedFamilyCode() const { return family; }
    } info;
    bool mirror = true;
    bool empty = false;
    Info *getinfo() { return empty ? nullptr : &info; }
    const Info *getinfo() const { return empty ? nullptr : &info; }
    bool isMirrorShell() const { return mirror; }
    static std::recursive_mutex &pollWriteMutex() { static std::recursive_mutex m; return m; }
    static constexpr uint32_t maxbluetoothage = 330;
    struct Point { uint32_t t; uint32_t gettime() const { return t; } } point{};
    const Point *lastValidStream() const { return point.t ? &point : nullptr; }
'''+methods+r'''
};
using SensorGlucoseData = Sensor;
struct streamdata { Sensor *hist; };
using jlong = int64_t;
using jint = int;
using jboolean = bool;
using JNIEnv = void;
using jclass = void *;
#define JNIEXPORT
#define JNICALL
#define JNI_FALSE false
#define fromjava(name) name
'''+placeholder+r'''
int main() {
    const int64_t start = 1'798'000'000'000LL;
    constexpr int64_t day = 86'400'000;
    auto gs1 = ManagedPresentationLifecycle::fromMillis(6, start, start + 14 * day, start + 24 * day);
    auto ican = ManagedPresentationLifecycle::fromMillis(3, start + day, 0, start + 29 * day);
    assert(gs1 && ican && gs1->expectedEndSec - gs1->startSec == 24 * day / 1000);
    assert(ican->officialEndSec == 0 && ican->expectedEndSec - ican->startSec == 28 * day / 1000);
    assert(!ManagedPresentationLifecycle::fromMillis(0, start, 0, start+day));
    assert(!ManagedPresentationLifecycle::fromMillis(16, start, 0, start+day));
    assert(!ManagedPresentationLifecycle::fromMillis(3, start, 0, start+500));
    assert(!ManagedPresentationLifecycle::fromMillis(3, start, 0, 0));
    assert(!ManagedPresentationLifecycle::fromMillis(3, start, -1, start+day));
    assert(!ManagedPresentationLifecycle::fromMillis(3, start, 0, (int64_t(UINT32_MAX)+1)*1000));
    Sensor candidate;
    streamdata wrapper{&candidate};
    const auto pointer = reinterpret_cast<jlong>(&wrapper);
    assert(!isManagedMirrorPlaceholder(nullptr, nullptr, 0, 6));
    assert(isManagedMirrorPlaceholder(nullptr, nullptr, pointer, 6)); // unstamped history shell
    candidate.setManagedPresentationLifecycle(*gs1);
    assert(isManagedMirrorPlaceholder(nullptr, nullptr, pointer, 6));
    assert(!isManagedMirrorPlaceholder(nullptr, nullptr, pointer, 3));
    candidate.info.family = 3;
    assert(!isManagedMirrorPlaceholder(nullptr, nullptr, pointer, 6));
    candidate.info.family = 6;
    candidate.info.haskAuth = true;
    assert(!isManagedMirrorPlaceholder(nullptr, nullptr, pointer, 6));
    candidate.info.haskAuth = false;
    candidate.info.siIdlen = 17;
    assert(!isManagedMirrorPlaceholder(nullptr, nullptr, pointer, 6));
    candidate.info.siIdlen = 0;
    candidate.mirror = false;
    assert(!isManagedMirrorPlaceholder(nullptr, nullptr, pointer, 6));
    assert(candidate.info.starttime == 100 && candidate.info.wearduration2 == 42);
    Sensor sender;
    assert(!sender.managedPresentationLifecycle());
    sender.info.family = 6;
    assert(sender.setManagedPresentationLifecycle(*gs1));
    assert(!sender.setManagedPresentationLifecycle(*gs1));
    assert(!sender.setManagedPresentationLifecycle(*ican));
    assert(sender.info.starttime == 100 && sender.info.wearduration2 == 42 && sender.info.family == 6);
    assert(sender.managedPresentationLifecycle()->family() == 6);
    assert(sender.managedPresentationLifecycle()->officialEndSec == gs1->officialEndSec);
    // Normal Clone and watch source use the identical offset and byte layout.
    Sensor follower;
    auto *to = reinterpret_cast<char *>(&follower.info) + Sensor::managedPresentationLifecycleOffset();
    auto *from = reinterpret_cast<char *>(&sender.info) + Sensor::managedPresentationLifecycleOffset();
    memcpy(to, from, sizeof(ManagedPresentationLifecycle));
    assert(follower.managedPresentationLifecycle()->expectedEndSec == gs1->expectedEndSec);
    assert(follower.info.family == 0 && follower.info.starttime == 100 && follower.info.wearduration2 == 42);
    follower.info.family = 3;
    assert(!follower.managedPresentationLifecycle());
    assert(follower.setManagedPresentationLifecycle(*ican));
    assert(follower.managedPresentationLifecycle()->officialEndSec == 0);
    // Actual late-life fresh stream is kept, not dates by themselves.
    const uint32_t now = ican->startSec + 20 * day / 1000;
    assert(!follower.managedPresentationLifecycleHoldsRoster(now, false));
    follower.point.t = now - 60;
    assert(follower.managedPresentationLifecycleHoldsRoster(now, false));
    assert(!follower.managedPresentationLifecycleHoldsRoster(now, true)); // removed/finished
    follower.point.t = now - 331;
    assert(!follower.managedPresentationLifecycleHoldsRoster(now, false));
    follower.point.t = now + 16;
    assert(!follower.managedPresentationLifecycleHoldsRoster(now, false));
    follower.point.t = ican->expectedEndSec;
    assert(!follower.managedPresentationLifecycleHoldsRoster(ican->expectedEndSec + 1, false));
    auto implausible = ManagedPresentationLifecycle::fromMillis(3, start, 0, start + 61*day);
    assert(!implausible);
    assert(follower.clearManagedPresentationLifecycle());
    assert(!follower.managedPresentationLifecycle());
    assert(!follower.clearManagedPresentationLifecycle());
    assert(follower.info.starttime == 100 && follower.info.wearduration2 == 42);
    assert(follower.setManagedPresentationLifecycle(*ican));
    follower.info.haskAuth = true;
    assert(!follower.managedPresentationLifecycle());
    assert(!follower.setManagedPresentationLifecycle(*ican));
    follower.info.haskAuth = false;
    follower.info.siIdlen = 17;
    assert(!follower.managedPresentationLifecycle());
    assert(!follower.setManagedPresentationLifecycle(*ican));
    follower.info.siIdlen = 0;
    follower.mirror = false;
    assert(!follower.managedPresentationLifecycle());
    assert(!follower.setManagedPresentationLifecycle(*ican));
    follower.mirror = true;
    follower.info.reservedS[0] = 0; // malformed versioned tag
    assert(!follower.managedPresentationLifecycle());
    follower.empty = true;
    assert(!follower.managedPresentationLifecycle());
    assert(!follower.setManagedPresentationLifecycle(*ican));
}
'''
with tempfile.TemporaryDirectory() as work:
    code = Path(work) / 'lifecycle.cpp'
    executable = Path(work) / 'lifecycle'
    code.write_text(harness)
    subprocess.run(['c++', '-std=c++20', '-I', str(cpp), str(code), '-o', str(executable)], check=True)
    subprocess.run([str(executable)], check=True)
print('managed source presentation lifecycle checks passed')
