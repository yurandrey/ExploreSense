// SPDX-License-Identifier: GPL-3.0-or-later
#include "exploresense_api/capture_journal.hpp"

#include <algorithm>
#include <stdexcept>
#include <utility>

namespace exploresense::api
{
namespace
{
bool ValidId(std::string const & id)
{
  return !id.empty() && id.size() <= 64 &&
      std::all_of(id.begin(),id.end(),[](char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
               (c >= '0' && c <= '9') || c == '-';
      });
}
bool ValidSegment(CaptureLog const & log)
{
  return !log.events.empty() && log.events.size() <= kMaxSegmentEvents;
}
}
CaptureJournal::CaptureJournal(IRecordStorage & storage,std::string id)
  : m_storage(storage),m_id(std::move(id))
{
  if(!ValidId(m_id)) throw std::invalid_argument("Invalid capture journal ID");
}
std::string CaptureJournal::Key(std::size_t index) const
{
  return "capture-" + m_id + "." + std::to_string(index);
}
CaptureReadResult CaptureJournal::Read(std::size_t index) const
{
  if(index >= kMaxJournalSegments) return {RecordStatus::Invalid,{},{}};
  auto result=m_storage.ReadRecord(Key(index));
  if(result.status != RecordStatus::Ok) return {result.status,{},{}};
  if(!result.record || result.record->version == 0) return {RecordStatus::Invalid,{},{}};
  auto const version=result.record->version;
  if(result.record->bytes.size()>kMaxSegmentBytes) return {RecordStatus::Invalid,version,{}};
  try
  {
    auto log=DecodeCapture(result.record->bytes);
    if(!ValidSegment(log)) return {RecordStatus::Invalid,version,{}};
    return {RecordStatus::Ok,version,std::move(log)};
  }
  catch(std::invalid_argument const &) { return {RecordStatus::Invalid,version,{}}; }
}
RecordStatus CaptureJournal::Append(std::size_t index,CaptureLog const & segment)
{
  if(index>=kMaxJournalSegments || !ValidSegment(segment)) return RecordStatus::Invalid;
  std::vector<std::uint8_t> bytes;
  try { bytes=EncodeCapture(segment); }
  catch(std::invalid_argument const &) { return RecordStatus::Invalid; }
  if(bytes.size()>kMaxSegmentBytes) return RecordStatus::Invalid;
  if(index!=0)
  {
    auto const prior=Read(index-1);
    if(prior.status==RecordStatus::Missing) return RecordStatus::Conflict;
    if(prior.status!=RecordStatus::Ok) return prior.status;
    // Rotation uses the same local epoch. Do not silently concatenate
    // different clock domains; a new recording ID is required after reset.
    if(prior.log->epoch!=segment.epoch || prior.log->events.back().receiptNs>segment.startNs ||
       prior.log->state==CaptureState::ClockReset)
      return RecordStatus::Invalid;
  }
  auto const key=Key(index);
  auto const existing=m_storage.ReadRecord(key);
  if(existing.status==RecordStatus::Ok)
  {
    if(!existing.record || existing.record->version==0) return RecordStatus::Invalid;
    return existing.record->bytes==bytes ? RecordStatus::Ok : RecordStatus::Conflict;
  }
  if(existing.status!=RecordStatus::Missing) return existing.status;
  // A conflict or unknown outcome never triggers replacement with a new
  // version. The owner retries this exact segment after reconciliation.
  return m_storage.ReplaceRecord(key,0,bytes).status;
}
JournalRecovery CaptureJournal::Recover() const
{
  std::optional<std::uint64_t> epoch;
  std::int64_t last=0;
  bool reset=false;
  for(std::size_t i=0;i<kMaxJournalSegments;++i)
  {
    auto const result=Read(i);
    if(result.status==RecordStatus::Missing) return {RecordStatus::Ok,i};
    if(result.status!=RecordStatus::Ok) return {result.status,i};
    auto const & log=*result.log;
    if(reset || (epoch && (*epoch!=log.epoch || last>log.startNs)))
      return {RecordStatus::Invalid,i};
    epoch=log.epoch;
    last=log.events.back().receiptNs;
    reset=log.state==CaptureState::ClockReset;
  }
  return {RecordStatus::Ok,kMaxJournalSegments};
}
}  // namespace exploresense::api
