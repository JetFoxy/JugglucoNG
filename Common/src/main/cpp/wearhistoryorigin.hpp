#pragma once

#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <string>
#include <string_view>

// Device-local provenance, deliberately outside info.dat/polls.dat: those files
// can arrive from a peer. This sidecar is not part of native sensor exchange.
// Access is serialized by SensorGlucoseData::pollWriteMutex().
class WearHistoryOrigin {
  enum State { Unread = -1, Unknown = 0, PeerOnly = 1, Local = 2, Unavailable = 3 };
  State state = Unread;
  uint64_t earliestLocalSec = 0;

  static std::string path(std::string_view directory) {
    return std::string(directory) + "/wear-history-origin";
  }

  State load(std::string_view directory) {
    if (state != Unread)
      return state;
    auto *file = std::fopen(path(directory).c_str(), "rb");
    if (!file)
      return state = errno == ENOENT ? Unknown : Unavailable;
    const int value = std::fgetc(file);
    earliestLocalSec = 0;
    if (value == Local) {
      uint64_t stored = 0;
      if (std::fread(&stored, sizeof(stored), 1, file) == 1)
        earliestLocalSec = stored;
    }
    std::fclose(file);
    return state = value == PeerOnly ? PeerOnly : value == Local ? Local : Unavailable;
  }

  bool save(std::string_view directory, State next, uint64_t nextEarliestLocalSec = 0) {
    const auto current = load(directory);
    if (current == next && (next != Local || earliestLocalSec == nextEarliestLocalSec))
      return true;
    auto *file = std::fopen(path(directory).c_str(), "wb");
    if (!file) {
      state = Unavailable;
      return false;
    }
    bool written = std::fputc(next, file) != EOF;
    if (written && next == Local && nextEarliestLocalSec > 0) {
      written = std::fwrite(&nextEarliestLocalSec, sizeof(nextEarliestLocalSec), 1, file) == 1;
    }
    const bool closed = std::fclose(file) == 0;
    state = written && closed ? next : Unavailable;
    if (state == Local)
      earliestLocalSec = nextEarliestLocalSec;
    return state == next;
  }

public:
  bool protectsExisting(std::string_view directory, bool hasSamples,
                        bool isLegacyMirror) {
    const auto origin = load(directory);
    // Unknown populated stores may have local readings. Only a shell with no
    // local driver may accept corrections without a peer-only sidecar.
    return origin == Local || origin == Unavailable ||
           (origin == Unknown && hasSamples && !isLegacyMirror);
  }

  // Phone-authored algorithm/calibration rebuilds may revise earlier peer-imported
  // slots strictly before the slot containing this watch's first locally measured
  // BLE sample, never the local slot itself or later ones.
  bool allowsAuthoritativeRebuildAt(std::string_view directory, uint32_t sampleSec,
                                    uint32_t gridStartSec = 0, uint32_t slotSec = 60) {
    const auto origin = load(directory);
    if (origin == PeerOnly)
      return true;
    if (origin != Local || earliestLocalSec == 0 || sampleSec == 0 ||
        static_cast<uint64_t>(sampleSec) >= earliestLocalSec)
      return false;
    if (gridStartSec > 0 && slotSec > 0 &&
        sampleSec >= gridStartSec && earliestLocalSec >= gridStartSec) {
      const uint64_t sampleSlot =
          (static_cast<uint64_t>(sampleSec) - gridStartSec) / slotSec;
      const uint64_t earliestSlot =
          (earliestLocalSec - gridStartSec) / slotSec;
      return sampleSlot < earliestSlot;
    }
    return true;
  }

  bool markLocal(std::string_view directory, uint32_t sampleSec = 0,
                 bool hadExistingSamples = false) {
    const auto current = load(directory);
    uint64_t nextEarliest = earliestLocalSec;
    if (sampleSec > 0) {
      if (current == PeerOnly || (current == Unknown && !hadExistingSamples)) {
        // Proven phone-only prior rows or an empty store: safe to record the
        // first watch-local timestamp boundary.
        nextEarliest = sampleSec;
      } else if (current == Local && earliestLocalSec > 0 && sampleSec < earliestLocalSec) {
        nextEarliest = sampleSec;
      }
      // If current == Unknown && hadExistingSamples (upgraded watch without a
      // sidecar), or current == Local with earliestLocalSec == 0 (legacy 1-byte
      // sidecar), keep nextEarliest == 0 so older rows stay strictly protected.
    }
    return save(directory, Local, nextEarliest);
  }
  bool markPeerOnly(std::string_view directory) {
    return load(directory) == PeerOnly ||
           (state == Unknown && save(directory, PeerOnly));
  }
};
