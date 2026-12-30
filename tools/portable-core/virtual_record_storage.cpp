// SPDX-License-Identifier: GPL-3.0-or-later
#include "virtual_record_storage.hpp"

#include <algorithm>
#include <stdexcept>
#include <utility>

namespace exploresense::test
{
using api::RecordStatus;
namespace
{
bool ValidKey(std::string_view key)
{
  return !key.empty() && key.size() <= 128 && key != "." && key != ".." &&
      std::all_of(key.begin(), key.end(), [](char c)
      { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
               (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.'; });
}
}
VirtualRecordStorage::VirtualRecordStorage(RecordLimits limits) : m_limits(limits)
{
  if (limits.maxRecords == 0 || limits.maxRecords > 65536 ||
      limits.maxRecordBytes == 0 || limits.maxRecordBytes > limits.capacityBytes)
    throw std::invalid_argument("Invalid virtual record limits");
}
api::ReadRecordResult VirtualRecordStorage::ReadRecord(std::string_view key) const
{
  if (!ValidKey(key)) return {RecordStatus::Invalid, std::nullopt};
  if (!m_available) return {RecordStatus::Io, std::nullopt};
  auto const it = m_records.find(key);
  if (it == m_records.end()) return {RecordStatus::Missing, std::nullopt};
  return {RecordStatus::Ok, it->second};
}
api::WriteRecordResult VirtualRecordStorage::ReplaceRecord(std::string_view key, api::RecordVersion expected,
                                                           std::span<std::uint8_t const> bytes)
{
  if (!ValidKey(key) || bytes.size() > m_limits.maxRecordBytes)
    return {RecordStatus::Invalid, std::nullopt};
  if (!m_available || m_next == 0) return {RecordStatus::Io, std::nullopt};
  auto it = m_records.find(key);
  auto const current = it == m_records.end() ? 0 : it->second.version;
  if (current != expected) return {RecordStatus::Conflict, std::nullopt};
  // Account for simultaneous old + staged new bytes. The quota counts
  // payload only, not allocator or physical filesystem overhead.
  if ((it == m_records.end() && m_records.size() >= m_limits.maxRecords) ||
      bytes.size() > m_limits.capacityBytes - m_used)
    return {RecordStatus::NoSpace, std::nullopt};
  auto const fault = std::exchange(m_fault, Fault::None);
  if (fault == Fault::BeforeStage) return {RecordStatus::Io, std::nullopt};
  api::Record staged{m_next, {}};
  if (!bytes.empty()) staged.bytes.assign(bytes.begin(), bytes.end());
  if (fault == Fault::AfterStage) return {RecordStatus::Io, std::nullopt};
  if (fault == Fault::BeforePublishUnknown)
  {
    m_available = false;
    return {RecordStatus::UnknownOutcome, std::nullopt};
  }
  auto const previousSize = it == m_records.end() ? std::size_t{0} : it->second.bytes.size();
  if (it == m_records.end()) m_records.emplace(std::string(key), std::move(staged));
  else it->second = std::move(staged);
  m_used = m_used - previousSize + bytes.size();
  auto const published = m_next++;
  if (fault == Fault::AfterPublishUnknown)
  {
    m_available = false;
    return {RecordStatus::UnknownOutcome, std::nullopt};
  }
  return {RecordStatus::Ok, published};
}
}  // namespace exploresense::test
