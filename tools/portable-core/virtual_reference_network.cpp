// SPDX-License-Identifier: GPL-3.0-or-later
#include "virtual_reference_network.hpp"

#include <limits>
#include <utility>

namespace exploresense::test
{
using namespace api;
bool VirtualReferenceServer::Add(ReferenceResource resource, std::vector<std::uint8_t> bytes)
{
  constexpr std::size_t budget = 32 * 1024 * 1024;
  if (!ValidReferenceResource(resource) || bytes.empty() ||
      bytes.size() > budget - m_bytes || m_resources.size() >= 256)
    return false;
  auto const size = bytes.size();
  if (!m_resources.emplace(std::move(resource), std::move(bytes)).second)
    return false;
  m_bytes += size;
  return true;
}
FetchResult VirtualReferenceServer::Read(ReferenceResource const & resource,
                                         std::uint64_t offset, std::size_t count) const
{
  auto const it = m_resources.find(resource);
  if (it == m_resources.end()) return {FetchStatus::Missing, {}};
  auto const & bytes = it->second;
  if (count == 0 || count > kMaxReferenceChunk || offset > bytes.size() ||
      count > bytes.size() - offset)
    return {FetchStatus::InvalidRange, {}};
  auto const start = static_cast<std::ptrdiff_t>(offset);
  return {FetchStatus::Ok, std::vector<std::uint8_t>(
      bytes.begin() + start, bytes.begin() + start + static_cast<std::ptrdiff_t>(count))};
}
FetchResult VirtualReferenceLink::Read(ReferenceResource const & resource,
                                       std::uint64_t offset, std::size_t count)
{
  if (m_attempts != std::numeric_limits<std::uint64_t>::max()) ++m_attempts;
  if (!m_online) return {FetchStatus::Offline, {}};
  auto result = m_server.Read(resource, offset, count);
  if (result.status != FetchStatus::Ok) return result;
  auto const fault = std::exchange(m_fault, Fault::None);
  switch (fault)
  {
  case Fault::None: return result;
  case Fault::Interrupted: return {FetchStatus::Interrupted, {}};
  case Fault::Io: return {FetchStatus::Io, {}};
  case Fault::ShortResponse: result.bytes.pop_back(); return result;
  case Fault::Corrupt: result.bytes.front() ^= 1u; return result;
  }
  return {FetchStatus::Io, {}};
}
}  // namespace exploresense::test
