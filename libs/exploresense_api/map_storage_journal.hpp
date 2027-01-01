// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/record_storage.hpp"

#include <algorithm>
#include <string>
#include <utility>

namespace exploresense::api
{
// Root IDs are opaque, stable platform-local identifiers, never archive
// input or synchronized data. The platform resolves/validates canonical
// roots and media identity independently. A missing active root is an
// unavailable storage, NOT permission to fall back to another root.
struct MapStorageSelection
{
  RecordVersion version=0;
  std::string active;
  std::string pending;
};
struct MapStorageJournalRead
{
  RecordStatus status;
  std::optional<MapStorageSelection> selection;
};

// One CAS record in a durable private store independent of removable media.
// During copying the source is authoritative. Only an explicit successful
// commit of a verified copy changes authority. Restart reads this record,
// never guesses from file presence or resumes an interrupted copy by itself.
// UnknownOutcome requires reopening and reconciliation before further
// map mutations. No source deletion, file copy, or platform activation here.
class MapStorageJournal final
{
public:
  static constexpr std::string_view kKey="map-storage-selection";
  static constexpr std::size_t kMaxRootBytes=4096;
  explicit MapStorageJournal(IRecordStorage & storage):m_storage(storage) {}

  MapStorageJournalRead Read() const
  {
    auto const result=m_storage.ReadRecord(kKey);
    if(result.status!=RecordStatus::Ok) return {result.status,{}};
    if(!result.record || result.record->version==0) return {RecordStatus::Invalid,{}};
    auto const & bytes=result.record->bytes;
    if(bytes.size()<8 || bytes.size()>8+2*kMaxRootBytes ||
       bytes[0]!='E' || bytes[1]!='S' || bytes[2]!='M' || bytes[3]!='1')
      return {RecordStatus::Invalid,{}};
    auto const a=std::size_t(bytes[4])*256+bytes[5];
    auto const b=std::size_t(bytes[6])*256+bytes[7];
    if(a>kMaxRootBytes || b>kMaxRootBytes || bytes.size()!=8+a+b)
      return {RecordStatus::Invalid,{}};
    auto const * p=reinterpret_cast<char const *>(bytes.data()+8);
    MapStorageSelection selection{result.record->version,std::string(p,a),std::string(p+a,b)};
    if(!ValidRoot(selection.active) || (!selection.pending.empty() &&
        (!ValidRoot(selection.pending) || selection.pending==selection.active)))
      return {RecordStatus::Invalid,{}};
    return {RecordStatus::Ok,std::move(selection)};
  }

  WriteRecordResult Initialize(std::string_view active)
  {
    if(!ValidRoot(active)) return {RecordStatus::Invalid,{}};
    return Write(0,active,{});
  }

  WriteRecordResult Begin(RecordVersion expected,std::string_view destination)
  {
    if(!ValidRoot(destination)) return {RecordStatus::Invalid,{}};
    auto const current=Read();
    if(current.status!=RecordStatus::Ok) return {current.status,{}};
    auto const & s=*current.selection;
    if(s.version!=expected || !s.pending.empty()) return {RecordStatus::Conflict,{}};
    if(s.active==destination) return {RecordStatus::Invalid,{}};
    return Write(expected,s.active,destination);
  }

  WriteRecordResult Abort(RecordVersion expected)
  {
    auto const current=Read();
    if(current.status!=RecordStatus::Ok) return {current.status,{}};
    auto const & s=*current.selection;
    if(s.version!=expected || s.pending.empty()) return {RecordStatus::Conflict,{}};
    return Write(expected,s.active,{});
  }

  // The caller must hold the storage owner lease and have verified and
  // durably published the entire destination for this exact transaction.
  // A stale completion cannot commit a different source/destination pair.
  WriteRecordResult CommitVerified(RecordVersion expected,std::string_view source,
                                   std::string_view destination)
  {
    auto const current=Read();
    if(current.status!=RecordStatus::Ok) return {current.status,{}};
    auto const & s=*current.selection;
    if(s.version!=expected || s.pending.empty() || s.active!=source || s.pending!=destination)
      return {RecordStatus::Conflict,{}};
    return Write(expected,s.pending,{});
  }

private:
  static bool ValidRoot(std::string_view value)
  {
    return !value.empty() && value.size()<=kMaxRootBytes &&
        std::all_of(value.begin(),value.end(),[](unsigned char c){return c>=32 && c!=127;});
  }
  WriteRecordResult Write(RecordVersion expected,std::string_view active,std::string_view pending)
  {
    std::vector<std::uint8_t> bytes{'E','S','M','1',
        static_cast<std::uint8_t>(active.size()>>8),static_cast<std::uint8_t>(active.size()),
        static_cast<std::uint8_t>(pending.size()>>8),static_cast<std::uint8_t>(pending.size())};
    bytes.reserve(8+active.size()+pending.size());
    bytes.insert(bytes.end(),active.begin(),active.end());
    bytes.insert(bytes.end(),pending.begin(),pending.end());
    return m_storage.ReplaceRecord(kKey,expected,bytes);
  }
  IRecordStorage & m_storage;
};
} // namespace exploresense::api
