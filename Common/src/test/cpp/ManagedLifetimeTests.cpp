// Lifetime of a managed Libre 3 across day 14 and day 15, and of a 28-day direct-stream
// sensor (iCan) across the roster's 14.5-day default, on the production Sensoren and
// SensorGlucoseData: real headers, real files, nothing re-implemented. Run by
// tools/test-libre3-lifetime.py, which also builds it for the phone's 4 KB page size.
#include "sensoren.hpp"

#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <string>

std::string_view globalbasedir;
Sensoren *sensors;
void sendstartsensors(int) {}
void SensorGlucoseData::prunedata() {}
#ifdef __APPLE__
extern "C" long sysconf(int) { return 4096; }
#endif

#define CHECK(condition)                                                       \
  do {                                                                         \
    if (!(condition)) {                                                        \
      std::fprintf(stderr, "%s:%d: %s [%s]\n", __FILE__, __LINE__, #condition, \
                   what.c_str());                                              \
      std::exit(1);                                                            \
    }                                                                          \
  } while (0)

namespace {
constexpr uint32_t minute = 60, day = 24 * 60 * minute;

int sent;
// Counts the records Clone's live walk reaches. It touches no member, so it may
// stand in for updatestream(), which needs a peer.
struct Probe : SensorGlucoseData {
  int count(crypt_t *, Connect *, int, int, int) {
    ++sent;
    return 2;
  }
};

struct Shell {
  std::filesystem::path dir;
  Sensoren all;
  SensorGlucoseData *hist = nullptr;

  Shell(const std::filesystem::path &root, int number)
      : dir(make(root, number)), all(keep(dir.string())) {
    sensors = &all;
  }
  // As Libre3BleManager.ensureNativeWindow opens it.
  void open(const char *name, uint32_t start, unsigned family, int wearDays) {
    hist = all.ensureDirectStreamShell(name, start, 32 * 24 * 60);
    if (hist && family)
      hist->getinfo()->setManagedFamilyCode(family);
    if (hist && wearDays)
      all.setWearDays(name, wearDays);
  }
  sensor *entry() { return all.getsensor(hist->sensorIndex); }
  // A second, newer entry in the same roster; hist keeps pointing at the first.
  SensorGlucoseData *openSecond(const char *name, uint32_t start, unsigned family, int wearDays) {
    SensorGlucoseData *first = hist;
    open(name, start, family, wearDays);
    SensorGlucoseData *second = hist;
    hist = first;
    return second;
  }
  int cloneCount() {
    sent = 0;
    int first = 0;
    all.update(nullptr, nullptr, 0, first, 1,
               static_cast<int (SensorGlucoseData::*)(crypt_t *, Connect *, int, int, int)>(&Probe::count),
               false, true); // Probe represents ordinary Clone's streaming walk.
    return sent;
  }
  bool cloneReaches() { return cloneCount() == 1; }
  bool retiredAt(uint32_t now) {
    entry()->finished = 0;
    all.checkinfo(hist->sensorIndex, now, [](const SensorGlucoseData *) { return false; });
    return entry()->finished != 0;
  }
  static std::filesystem::path make(const std::filesystem::path &root, int number) {
    auto dir = root / std::to_string(number);
    std::filesystem::create_directories(dir);
    return dir;
  }
  // Sensoren keeps a view of its base directory.
  static std::string_view keep(std::string path) { return *new std::string(std::move(path)); }
};
} // namespace

int main(int, char **argv) {
  const std::filesystem::path root = argv[1];
  const uint32_t now = static_cast<uint32_t>(time(nullptr));
  int number = 0;
  {
    const std::string what = "Wear Clone metadata excludes setup bytes";
    Shell shell(root, number++);
    shell.open("0D1234ABC", now - day, 3, 15);
    using Info = SensorGlucoseData::Info;
    auto &source = *shell.hist->getinfo();
    // Fill each setup/credential region independently with known markers.
    std::memset(source.ident.data, 0xA1, sizeof(source.ident.data));
    std::memset(source.info.data, 0xA2, sizeof(source.info.data));
    std::memset(source.streamingAuthenticationData, 0xA3, sizeof(source.streamingAuthenticationData));
    std::memset(source.deviceaddress, 0xA4, sizeof(source.deviceaddress));
    std::memset(source.kAuth, 0xA5, sizeof(source.kAuth));
    source.haskAuth = true;
    source.wearduration2 = 15 * 24 * 60;
    source.warmup2 = 60;
    Info safe{};
    const auto parts = shell.hist->wearCloneMetadataParts(safe);
    auto contains = [&](size_t offset, size_t length) {
      for (const auto &part : parts)
        if (static_cast<size_t>(part.offset) < offset + length &&
            offset < static_cast<size_t>(part.offset + part.datalen)) return true;
      return false;
    };
    CHECK(!parts.empty());
    CHECK(safe.starttime == source.starttime && safe.interval == source.interval);
    CHECK(safe.days == source.days && safe.managedFamilyCode() == 3);
    CHECK(safe.wearduration2 == source.wearduration2);
    CHECK(!contains(offsetof(Info, ident) + offsetof(decltype(Info::ident), data), sizeof(source.ident.data)));
    CHECK(!contains(offsetof(Info, info), sizeof(source.info)));
    CHECK(!contains(offsetof(Info, streamingAuthenticationData), sizeof(source.streamingAuthenticationData)));
    CHECK(!contains(offsetof(Info, deviceaddress), sizeof(source.deviceaddress)));
    CHECK(!contains(offsetof(Info, kAuth), sizeof(source.kAuth)));
    CHECK(!contains(offsetof(Info, pollcount), sizeof(source.pollcount)));
    // Legacy Libre 3 has an actual PIN in the first union: never include it.
    source.interval = SensorGlucoseData::interval5;
    source.pin = 0xA6A6A6A6u;
    source.setManagedFamilyCode(0);
    const auto libre = shell.hist->wearCloneMetadataParts(safe);
    CHECK(!libre.empty());
    for (const auto &part : libre)
      CHECK(part.offset + part.datalen <= offsetof(Info, pin) ||
            part.offset >= offsetof(Info, pin) + sizeof(source.pin));
    // Managed L3 may retain legacy NFC setup in the same union during
    // conversion. Its negotiated lifecycle remains in the second union.
    source.interval = 60;
    source.setManagedFamilyCode(SensorGlucoseData::managedLibre3Family);
    const auto managedLibre = shell.hist->wearCloneMetadataParts(safe);
    CHECK(!managedLibre.empty() && safe.wearduration2 == source.wearduration2);
    for (const auto &part : managedLibre)
      CHECK(part.offset + part.datalen <= offsetof(Info, pin) ||
            part.offset >= offsetof(Info, pin) + sizeof(source.pin));
    // Sibionics receives only the public subtype flags, never device/token/QR bytes.
    source.setManagedFamilyCode(0);
    source.sibionics = true;
    source.notchinese = true;
    source.siType = 3;
    const auto sibi = shell.hist->wearCloneMetadataParts(safe);
    CHECK(!sibi.empty() && safe.notchinese && safe.siType == 3);
    for (const auto &part : sibi)
      CHECK(part.offset + part.datalen <= offsetof(Info, siDeviceNamelen) ||
            part.offset >= offsetof(Info, pollcount));
    // Dexcom is allowed on Watch Clone using the same authenticated pairing
    // trust model as ordinary Clone, while still omitting pairing keys, BLE
    // device name/address, and QR setup strings.
    source.sibionics = false;
    source.dexcom = true;
    source.warmup = 30;
    source.wearduration = 10 * 24 * 60;
    CHECK(shell.hist->canShareWearCloneReadOnly());
    const auto dex = shell.hist->wearCloneMetadataParts(safe);
    CHECK(!dex.empty() && safe.dexcom && safe.warmup == 30 && safe.wearduration == 10 * 24 * 60);
    for (const auto &part : dex) {
      CHECK(part.offset + part.datalen <= offsetof(SensorGlucoseData::Info, sharedKey) ||
            part.offset >= offsetof(SensorGlucoseData::Info, pollcount));
      CHECK(part.offset + part.datalen <= offsetof(SensorGlucoseData::Info, deviceaddress) ||
            part.offset >= offsetof(SensorGlucoseData::Info, deviceaddress) + SensorGlucoseData::deviceaddresslen);
      CHECK(part.offset + part.datalen <= offsetof(SensorGlucoseData::Info, siIdlen) ||
            part.offset >= offsetof(SensorGlucoseData::Info, siId) + sizeof(source.siId));
    }
    // Redact embedded 4-digit Dexcom pairing PINs from diagnostic log paths/names.
    CHECK(dexcom::redactSensorNameForLog("M123456789014567") == "M12345678901****");
    CHECK(dexcom::redactSensorNameForLog("SIBI:U99T345GHS4") == "SIBI:U99T345GHS4");
    CHECK(dexcom::redactSensorPathForLog("sensors/M123456789014567/info.dat") ==
          "sensors/M12345678901****/info.dat");
    CHECK(dexcom::redactSensorPathForLog("/data/user/0/app/files/sensors/M123456789014567/polls.dat") ==
          "/data/user/0/app/files/sensors/M12345678901****/polls.dat");
    CHECK(dexcom::redactSensorPathForLog("mirror/calibration/56789014567.json") ==
          "mirror/calibration/5678901****.json");
    CHECK(dexcom::redactSensorPathForLog("sensors/SIBI:U99T345GHS4/polls.dat") ==
          "sensors/SIBI:U99T345GHS4/polls.dat");
    CHECK(dexcom::redactSensorPathForLog("sensors/sensors.dat") == "sensors/sensors.dat");
  }
  for (int wear : {14, 15}) {
    for (uint32_t edge : {14 * day, 14 * day + day / 2, 15 * day}) {
      for (int offset = -3; offset <= 3; ++offset) {
        const uint32_t age = edge + offset * static_cast<int>(minute);
        const std::string what = std::to_string(wear) + " days rated, minute " + std::to_string(age / minute);
        Shell shell(root, number++);
        shell.open("0D1234ABC", now - age, SensorGlucoseData::managedLibre3Family, wear);
        CHECK(shell.hist);
        CHECK(shell.hist->getstarttime() == now - age);
        // Native calls the shell a Libre 2 by elimination; its wear must not be read as one.
        CHECK(shell.hist->isLibre2());
        CHECK(shell.hist->getweardurationMIN() == wear * 24 * 60);
        CHECK(shell.hist->officialendtime() == now - age + wear * day);
        CHECK(shell.hist->expectedEndTime() == shell.hist->officialendtime());
        // Never read as a Sibionics.
        CHECK(!shell.all.isSibionics(shell.hist->sensorIndex));
        // The sensor decides when it stops; it has a day past its rated wear.
        if (age == wear * day + day)
          continue; // the clock moves while this runs
        const bool within = age < wear * day + day;
        CHECK(shell.cloneReaches() == within);
        CHECK(shell.retiredAt(now) == !within);
      }
    }
  }
  {
    const std::string what = "wear not reported yet";
    Shell shell(root, number++);
    shell.open("0D1234ABC", now - 13 * day, SensorGlucoseData::managedLibre3Family, 0);
    CHECK(shell.hist->getweardurationMIN() == 14 * 24 * 60);
    CHECK(shell.cloneReaches());
    CHECK(!shell.retiredAt(now));
  }
  {
    const std::string what = "reopened with the stored wear";
    const int same = number++;
    { Shell shell(root, same); shell.open("0D1234ABC", now - 14 * day - minute, SensorGlucoseData::managedLibre3Family, 15); }
    Shell shell(root, same);
    shell.open("0D1234ABC", now - 14 * day - minute, 0, 0);
    CHECK(shell.hist->isManagedLibre3());
    CHECK(shell.hist->officialendtime() == shell.hist->getstarttime() + 15 * day);
    CHECK(shell.hist->pollStorageCapacity() >= 32 * 24 * 60);
    CHECK(shell.cloneReaches());
    CHECK(!shell.retiredAt(now));
  }
  // A 28-day direct-stream sensor (iCan, family 3): the roster carries no
  // wear duration for it, so its roster end is the 14.5-day default, while
  // the record itself carries 28 days. Clone's live walk must follow the
  // record, not stop at day 14.5 while the sensor keeps running.
  for (uint32_t age : {14 * day + day / 2 + minute, 15 * day, 27 * day, 28 * day - minute, 28 * day + minute}) {
    const std::string what = "28-day direct-stream, minute " + std::to_string(age / minute);
    Shell shell(root, number++);
    shell.open("ICAN28TEST000001", now - age, 3, 28);
    CHECK(shell.hist);
    CHECK(shell.hist->getstarttime() == now - age);
    // The record's own end, from wearduration2, is the full 28 days.
    CHECK(shell.hist->getmaxtime() == now - age + 28 * day);
    // The roster default is still 14.5 days and must not read as Sibionics.
    CHECK(shell.entry()->maxtime() == now - age + 14 * day + day / 2);
    CHECK(!shell.all.isSibionics(shell.hist->sensorIndex));
    CHECK(shell.cloneReaches() == (age < 28 * day));
  }
  // GS1 has a default native shell duration, but the actual source may still
  // be reading after day 14.5. Exercise the real Clone walk and active roster
  // on both a family-stamped source and a pure receiver with the same info.dat
  // metadata bytes. No native poll chronology or capacity is changed.
  for (unsigned family : {6u, 0u}) {
    const std::string what = family ? "GS1 real source lifecycle" : "GS1 Clone receiver lifecycle";
    const uint32_t start = now - 20 * day;
    const auto source = ManagedPresentationLifecycle::fromMillis(6, int64_t(start) * 1000,
        int64_t(start + 14 * day) * 1000, int64_t(start + 24 * day) * 1000);
    CHECK(source);
    Shell shell(root, number++);
    shell.open("GS1LIFETIME0001", start, family, 0);
    CHECK(shell.hist);
    const auto oldMax = shell.hist->getmaxtime(false);
    const auto oldCapacity = shell.hist->pollStorageCapacity();
    CHECK(oldMax < now);
    CHECK(shell.entry()->maxtime() < now);
    // The real transfer is a single slice at this unchanged info.dat offset.
    if (family) CHECK(shell.hist->setManagedPresentationLifecycle(*source));
    else std::memcpy(reinterpret_cast<char *>(shell.hist->getinfo()) +
                    SensorGlucoseData::managedPresentationLifecycleOffset(), &*source, sizeof(*source));
    CHECK(shell.hist->managedPresentationLifecycle()->expectedEndSec == start + 24 * day);
    CHECK(shell.hist->getstarttime() == start);
    CHECK(shell.hist->getmaxtime(false) == oldMax);
    CHECK(shell.hist->pollStorageCapacity() == oldCapacity);
    CHECK(shell.cloneCount() == 0); // dates alone are not freshness
    CHECK(shell.retiredAt(now));
    shell.entry()->reactivateFromData();
    const uint32_t terminal = now - minute;
    CHECK(shell.hist->savepollallIDsQuiet<60>(terminal, (terminal - start) / minute,
          110, 0, 0.0f, 0, 0, family != 0));
    CHECK(shell.hist->lastValidStream()->gettime() == terminal);
    CHECK(shell.hist->getstarttime() == start);
    CHECK(shell.cloneReaches());
    CHECK(!shell.retiredAt(now));
    CHECK(shell.retiredAt(now + 600)); // otherwise current metadata + stale reading
    shell.entry()->reactivateFromData();
    shell.hist->getinfo()->setManagedFamilyCode(3); // a different sensor family cannot use it
    CHECK(!shell.hist->managedPresentationLifecycle());
    CHECK(shell.cloneCount() == 0);
    CHECK(shell.retiredAt(now));
    shell.entry()->reactivateFromData();
    shell.hist->getinfo()->setManagedFamilyCode(family);
    CHECK(shell.all.removesensor(shell.hist->sensorIndex));
    CHECK(shell.entry()->wasRemovedByUser());
    CHECK(!shell.hist->managedPresentationLifecycle());
    CHECK(shell.cloneCount() == 0);
    shell.all.checkinfo(shell.hist->sensorIndex, now);
    CHECK(shell.entry()->wasRemovedByUser()); // no revival from current terminal
  }
  {
    // A newer, already expired entry must not stop live updates for an
    // older 28-day sensor behind it in the roster.
    const std::string what = "expired newer entry before 28-day sensor";
    Shell shell(root, number++);
    shell.open("ICAN28TEST000001", now - 20 * day, 3, 28);
    shell.hist->getinfo()->pollcount = 1; // has readings: not an unused slot to reuse
    SensorGlucoseData *newer = shell.openSecond("0D1234ABC", now - 16 * day,
                                                SensorGlucoseData::managedLibre3Family, 14);
    CHECK(newer);
    CHECK(shell.cloneCount() == 1);
  }
  {
    // An expired Sibionics record kept unfinished by custom calibration:
    // getmaxtime() rolls its end to now + 7 days for history backfill, but
    // Clone's live walk must use the record end before that extension, or
    // the record stays eligible for live sending indefinitely.
    const std::string what = "expired Sibionics with custom calibration";
    Shell shell(root, number++);
    shell.open("SIBIONICS60D0001", now - 60 * day, 0, 0);
    CHECK(shell.hist);
    auto *info = shell.hist->getinfo();
    info->sibionics = true;
    info->useCustomCalibration = 1;
    shell.entry()->halfdays = maxdaysSI * 2;
    CHECK(shell.all.isSibionics(shell.hist->sensorIndex));
    // checkinfo() leaves it unfinished: the rolling extension is intact.
    shell.all.checkinfo(shell.hist->sensorIndex, now);
    CHECK(shell.entry()->finished == 0);
    CHECK(shell.hist->getmaxtime() > now);
    CHECK(shell.hist->getmaxtime(false) < now);
    CHECK(shell.cloneCount() == 0);
    // Without custom calibration the same record is retired as before.
    info->useCustomCalibration = 0;
    CHECK(shell.retiredAt(now));
    CHECK(shell.cloneCount() == 0);
  }
  std::puts("managed lifetime: ok");
  return 0;
}
