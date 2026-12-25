#pragma once

#include <atomic>
#include <cstdint>

namespace df
{
// Anonymous local counters only. No country names, positions or network I/O.
// Atomic because the tile reader, upload thread and render thread are separate.
struct DownloadedCoverageDiagnostics
{
  std::atomic<uint64_t> m_installedRegions{0};
  std::atomic<uint64_t> m_tileRequests{0};
  std::atomic<uint64_t> m_matchingRegions{0};
  std::atomic<uint64_t> m_sourceTriangles{0};
  std::atomic<uint64_t> m_clippedTriangles{0};
  std::atomic<uint64_t> m_shapesQueued{0};
  std::atomic<uint64_t> m_bucketsUploaded{0};
  std::atomic<uint64_t> m_visibleGroups{0};
  std::atomic<int> m_zoom{0};

  void ResetTileCounters()
  {
    m_tileRequests.store(0);
    m_matchingRegions.store(0);
    m_sourceTriangles.store(0);
    m_clippedTriangles.store(0);
    m_shapesQueued.store(0);
    m_bucketsUploaded.store(0);
    m_visibleGroups.store(0);
    m_zoom.store(0);
  }
};

inline DownloadedCoverageDiagnostics g_downloadedCoverageDiagnostics;
// Shared render/read policy, independent of diagnostic counters and resets.
inline constexpr int kDefaultDownloadedCoverageMaxZoom = 9;
inline constexpr int kMinDownloadedCoverageMaxZoom = 1;
inline constexpr int kMaxDownloadedCoverageMaxZoom = 17;
inline std::atomic<int> g_downloadedCoverageMaxZoom{kDefaultDownloadedCoverageMaxZoom};
}  // namespace df
