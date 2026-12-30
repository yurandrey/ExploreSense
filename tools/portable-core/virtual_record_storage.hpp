// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/record_storage.hpp"

#include <cstddef>
#include <map>
#include <string>

namespace exploresense::test
{
struct RecordLimits
{
  std::size_t maxRecords = 128;
  std::size_t maxRecordBytes = 1024 * 1024;
  std::size_t capacityBytes = 8 * 1024 * 1024;
};

class VirtualRecordStorage final : public api::IRecordStorage
{
public:
  enum class Fault { None, BeforeStage, AfterStage, BeforePublishUnknown, AfterPublishUnknown };
  explicit VirtualRecordStorage(RecordLimits limits = {});
  VirtualRecordStorage(VirtualRecordStorage const &) = delete;
  VirtualRecordStorage & operator=(VirtualRecordStorage const &) = delete;
  api::ReadRecordResult ReadRecord(std::string_view key) const override;
  api::WriteRecordResult ReplaceRecord(std::string_view key, api::RecordVersion expected,
                                       std::span<std::uint8_t const> bytes) override;
  // One-shot fault, consumed only by a valid, admitted replacement attempt.
  void InjectNext(Fault fault) { m_fault = fault; }
  void SetAvailable(bool available) { m_available = available; }
  // Simulated restart preserves durable records/version counter, discards
  // volatile fault state. No process or actual filesystem is restarted.
  void Restart() { m_fault = Fault::None; m_available = true; }
  std::size_t UsedBytes() const { return m_used; }
  std::size_t Count() const { return m_records.size(); }

private:
  RecordLimits m_limits;
  std::map<std::string, api::Record, std::less<>> m_records;
  std::size_t m_used = 0;
  api::RecordVersion m_next = 1;
  Fault m_fault = Fault::None;
  bool m_available = true;
};
}  // namespace exploresense::test
