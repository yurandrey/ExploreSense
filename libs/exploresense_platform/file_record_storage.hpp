// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/record_storage.hpp"

#include <filesystem>
#include <map>
#include <memory>
#include <string>

namespace exploresense::platform
{
struct FileRecordLimits
{
  std::size_t maxRecords=4096;
  std::uint64_t maxRecordBytes=8*1024*1024;
  std::uint64_t capacityBytes=64*1024*1024;
};

// Dedicated, already existing, trusted private local directory. Only one
// cooperative owner (OS lock); all calls serialized. No cloud/SAF/network
// filesystem, hostile external writers, or directory relocation supported.
// POSIX: sync staged file, atomic rename, sync containing directory.
// Windows: flush staged file, same-volume replace with write-through.
// Durability is the OS acknowledgement, not a physical power-loss guarantee.
// Unknown publication result disables access until reopen/reconciliation.
class FileRecordStorage final : public api::IRecordStorage
{
public:
  explicit FileRecordStorage(std::filesystem::path directory,FileRecordLimits limits={});
  ~FileRecordStorage() override;
  FileRecordStorage(FileRecordStorage const &)=delete;
  FileRecordStorage & operator=(FileRecordStorage const &)=delete;
  api::RecordStatus OpenStatus() const { return m_status; }
  api::ReadRecordResult ReadRecord(std::string_view key) const override;
  api::WriteRecordResult ReplaceRecord(std::string_view key,api::RecordVersion expected,
                                      std::span<std::uint8_t const> bytes) override;
private:
  struct Lock;
  struct Metadata { api::RecordVersion version; std::uint64_t size; };
  api::RecordStatus Scan();
  std::filesystem::path Path(std::string_view key) const;
  std::filesystem::path m_directory;
  FileRecordLimits m_limits;
  std::unique_ptr<Lock> m_lock;
  std::map<std::string,Metadata,std::less<>> m_index;
  std::uint64_t m_used=0;
  api::RecordVersion m_next=1;
  api::RecordStatus m_status=api::RecordStatus::Io;
};
}  // namespace exploresense::platform
