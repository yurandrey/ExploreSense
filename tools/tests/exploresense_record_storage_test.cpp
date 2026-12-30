// SPDX-License-Identifier: GPL-3.0-or-later
#include "../portable-core/virtual_record_storage.hpp"
#include "workspace/revision.hpp"

#include <array>
#include <cstdlib>
#include <iostream>
#include <stdexcept>

namespace
{
using namespace exploresense::api;
using exploresense::test::VirtualRecordStorage;
using Fault = VirtualRecordStorage::Fault;
unsigned checks = 0;
void Check(bool ok, char const * message)
{
  ++checks;
  if (!ok) { std::cerr << "Record storage failure: " << message << '\n'; std::exit(1); }
}
void Contract()
{
  VirtualRecordStorage store({2, 8, 10});
  IRecordStorage & port = store;
  std::array<std::uint8_t, 4> a{1, 2, 3, 4};
  std::array<std::uint8_t, 7> b{5, 6, 7, 8, 9, 10, 11};
  Check(port.ReadRecord("a").status == RecordStatus::Missing, "Initially missing");
  for (auto key : {"", ".", "..", "a/b", "a\\b", "a b", "a:b"})
    Check(port.ReadRecord(key).status == RecordStatus::Invalid &&
          port.ReplaceRecord(key, 0, a).status == RecordStatus::Invalid, "Logical key validation");
  auto first = port.ReplaceRecord("a", 0, a);
  Check(first.status == RecordStatus::Ok && first.version && *first.version != 0, "Create");
  auto snapshot = port.ReadRecord("a");
  Check(snapshot.status == RecordStatus::Ok && snapshot.record &&
        snapshot.record->bytes == std::vector<std::uint8_t>(a.begin(), a.end()), "Read snapshot");
  snapshot.record->bytes.front() = 99;
  Check(port.ReadRecord("a").record->bytes.front() == 1, "Independent snapshot");
  Check(port.ReplaceRecord("a", 0, a).status == RecordStatus::Conflict, "Create conflict");
  Check(port.ReplaceRecord("a", *first.version, b).status == RecordStatus::NoSpace, "Staging quota");
  Check(port.ReadRecord("a").record->version == *first.version && store.UsedBytes() == 4, "No loss");
  Check(port.ReplaceRecord("a", *first.version, std::array<std::uint8_t, 9>{}).status ==
        RecordStatus::Invalid, "Size cap");
  auto second = port.ReplaceRecord("b", 0, a);
  Check(second.status == RecordStatus::Ok && second.version && *second.version > *first.version,
        "Monotonic versions");
  Check(port.ReplaceRecord("c", 0, {}).status == RecordStatus::NoSpace, "Record count cap");
  Check(port.ReplaceRecord("a", *first.version, a).status == RecordStatus::NoSpace, "Peak quota");
  auto empty = port.ReplaceRecord("b", *second.version, {});
  Check(empty.status == RecordStatus::Ok && store.UsedBytes() == 4 && store.Count() == 2, "Empty not deleted");
  auto update = port.ReplaceRecord("a", *first.version, a);
  Check(update.status == RecordStatus::Ok && update.version && *update.version > *empty.version,
        "Atomic replace");
  Check(port.ReplaceRecord("a", *first.version, a).status == RecordStatus::Conflict, "Stale version");
  store.SetAvailable(false);
  Check(port.ReadRecord("a").status == RecordStatus::Io &&
        port.ReplaceRecord("a", *update.version, a).status == RecordStatus::Io, "Unavailable");
  store.Restart();
  Check(port.ReadRecord("a").record->version == *update.version, "Durability model");
}
void Recovery()
{
  using namespace workspace;
  RevisionUuid object{}, author{};
  object[0] = 1;
  author[0] = 2;
  Revision first(object, author, "note", {}, false, {1, 2, 3});
  RevisionHistory history(object, "note", {first});
  auto edit = history.Edit(author, false, {4, 5, 6});
  auto const oldBytes = first.Encode();
  auto const newBytes = edit.Encode();
  for (auto fault : {Fault::BeforeStage, Fault::AfterStage, Fault::BeforePublishUnknown, Fault::AfterPublishUnknown})
  {
    VirtualRecordStorage store;
    IRecordStorage & port = store;
    auto created = port.ReplaceRecord("note-head", 0, oldBytes);
    Check(created.status == RecordStatus::Ok && created.version.has_value(), "Create real ESR1 record");
    store.InjectNext(fault);
    Check(port.ReplaceRecord("note-head", 0, newBytes).status == RecordStatus::Conflict, "Conflict does not consume fault");
    auto result = port.ReplaceRecord("note-head", *created.version, newBytes);
    bool const unknown = fault == Fault::BeforePublishUnknown || fault == Fault::AfterPublishUnknown;
    Check(result.status == (unknown ? RecordStatus::UnknownOutcome : RecordStatus::Io) && !result.version,
          "Explicit write outcome");
    if (unknown) Check(port.ReadRecord("note-head").status == RecordStatus::Io, "Reconnect required");
    store.Restart();
    auto recovered = port.ReadRecord("note-head");
    Check(recovered.status == RecordStatus::Ok && recovered.record, "Read recovered record");
    bool const published = fault == Fault::AfterPublishUnknown;
    auto const & expected = published ? edit : first;
    auto decoded = Revision::Decode(expected.Id(), recovered.record->bytes);
    Check(decoded.Id() == expected.Id() && decoded.Payload() == expected.Payload(), "No torn ESR1 revision");
    Check(published ? recovered.record->version > *created.version : recovered.record->version == *created.version,
          "Recovered version");
    if (published)
      Check(port.ReplaceRecord("note-head", *created.version, newBytes).status == RecordStatus::Conflict,
            "Blind retry cannot overwrite published record");
    else
      Check(port.ReplaceRecord("note-head", *created.version, newBytes).status == RecordStatus::Ok,
            "Reconciled retry");
    Check(Revision::Decode(edit.Id(), port.ReadRecord("note-head").record->bytes).Id() == edit.Id(),
          "Correct final revision");
  }
  VirtualRecordStorage a, b;
  Check(a.ReplaceRecord("x", 0, oldBytes).status == RecordStatus::Ok &&
        b.ReadRecord("x").status == RecordStatus::Missing, "Independent virtual devices");
}
}
int main()
{
  Contract();
  Recovery();
  bool rejected = false;
  try { VirtualRecordStorage invalid({0, 1, 1}); }
  catch (std::invalid_argument const &) { rejected = true; }
  Check(rejected, "Invalid limits");
  std::cout << checks << " ExploreSense virtual record storage checks passed\n";
}
