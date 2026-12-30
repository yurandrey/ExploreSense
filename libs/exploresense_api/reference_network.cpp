// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/reference_network.hpp"

#include <algorithm>
#include <stdexcept>
#include <tuple>

namespace exploresense::api
{
bool ReferenceResource::operator<(ReferenceResource const & other) const
{
  return std::tie(kind, provider, key) < std::tie(other.kind, other.provider, other.key);
}
namespace
{
bool ValidId(std::string const & value, std::size_t max)
{
  return !value.empty() && value.size() <= max && value != "." && value != ".." &&
         std::all_of(value.begin(), value.end(), [](char c)
         { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                  (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-'; });
}
bool ValidFailure(FetchStatus status)
{
  switch (status)
  {
  case FetchStatus::Denied: case FetchStatus::InvalidRange: case FetchStatus::Offline:
  case FetchStatus::Missing: case FetchStatus::Interrupted: case FetchStatus::Io:
  case FetchStatus::InvalidResponse: return true;
  case FetchStatus::Ok: return false;
  }
  return false;
}
}
bool ValidReferenceResource(ReferenceResource const & resource)
{
  switch (resource.kind)
  {
  case ReferenceKind::Map: case ReferenceKind::MapMetadata: case ReferenceKind::Terrain:
  case ReferenceKind::Imagery: case ReferenceKind::Weather:
    return ValidId(resource.provider, 64) && ValidId(resource.key, 256);
  }
  return false;
}
ReferenceGate::ReferenceGate(IReferenceTransport & transport, std::span<ReferenceDescriptor const> catalog)
  : m_transport(transport)
{
  if (catalog.size() > kMaxResources)
    throw std::invalid_argument("Reference catalog capacity");
  for (auto const & item : catalog)
  {
    if (!ValidReferenceResource(item.resource) || item.size == 0 ||
        !m_catalog.emplace(item.resource, item.size).second)
      throw std::invalid_argument("Invalid or duplicate reference descriptor");
  }
}
std::optional<std::uint64_t> ReferenceGate::SizeOf(ReferenceResource const & resource) const
{
  auto const it=m_catalog.find(resource);
  if(it==m_catalog.end()) return {};
  return it->second;
}
FetchResult ReferenceGate::Read(ReferenceResource const & resource, std::uint64_t offset, std::size_t count)
{
  if (!ValidReferenceResource(resource))
    return {FetchStatus::Denied, {}};
  auto const it = m_catalog.find(resource);
  if (it == m_catalog.end())
    return {FetchStatus::Denied, {}};
  if (count == 0 || count > kMaxReferenceChunk || offset > it->second || count > it->second - offset)
    return {FetchStatus::InvalidRange, {}};
  auto result = m_transport.Read(resource, offset, count);
  if (result.status == FetchStatus::Ok)
  {
    if (result.bytes.size() != count)
      return {FetchStatus::InvalidResponse, {}};
    return result;
  }
  if (!ValidFailure(result.status) || !result.bytes.empty())
    return {FetchStatus::InvalidResponse, {}};
  return result;
}
}  // namespace exploresense::api
