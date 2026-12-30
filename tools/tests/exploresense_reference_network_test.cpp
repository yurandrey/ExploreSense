// SPDX-License-Identifier: GPL-3.0-or-later
#include "../portable-core/virtual_reference_network.hpp"
#include "../portable-core/virtual_scheduler.hpp"
#include "exploresense_api/task_coordinator.hpp"
#include "workspace/revision.hpp"

#include <array>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <stdexcept>

namespace
{
using namespace exploresense::api;
using namespace exploresense::test;
unsigned checks = 0;
void Check(bool ok, char const * message)
{
  ++checks;
  if (!ok) { std::cerr << "Reference network failure: " << message << '\n'; std::exit(1); }
}
void Scenario()
{
  ReferenceResource const map{ReferenceKind::Map, "fixture", "region_v1"};
  ReferenceResource const dem{ReferenceKind::Terrain, "fixture", "tile_v1"};
  ReferenceResource const absent{ReferenceKind::Imagery, "fixture", "missing_v1"};
  std::vector<std::uint8_t> const payload{1,2,3,4,5,6,7,8};
  VirtualReferenceServer server;
  Check(server.Add(map, payload) && server.Add(dem, {9,8,7}), "Reference fixtures");
  Check(!server.Add(map, {0}), "Immutable key");
  VirtualReferenceLink a(server), b(server);
  std::array<ReferenceDescriptor, 3> const catalog{{{map, 8}, {dem, 3}, {absent, 2}}};
  ReferenceGate gateA(a, catalog), gateB(b, catalog);
  IReferenceTransport & first = gateA;
  IReferenceTransport & second = gateB;
  for (auto const & denied : std::array<ReferenceResource, 5>{{
      {ReferenceKind::Map, "other", "region_v1"},
      {ReferenceKind::Weather, "fixture", "region_v1"},
      {ReferenceKind::Map, "fixture", "../private"},
      {ReferenceKind::Map, "fixture", "https://host/file"},
      {static_cast<ReferenceKind>(99), "fixture", "region_v1"}}})
    Check(first.Read(denied, 0, 1).status == FetchStatus::Denied, "Unregistered or invalid capability");
  Check(first.Read(map, 0, 0).status == FetchStatus::InvalidRange &&
        first.Read(map, 7, 2).status == FetchStatus::InvalidRange &&
        first.Read(map, std::numeric_limits<std::uint64_t>::max(), 1).status == FetchStatus::InvalidRange &&
        first.Read(map, 0, kMaxReferenceChunk + 1).status == FetchStatus::InvalidRange, "Range checks");
  Check(a.Attempts() == 0, "Denied calls never reach transport");
  Check(first.Read(absent, 0, 2).status == FetchStatus::Missing, "Authorized absent fixture");
  Check(first.Read(dem, 0, 3).bytes == std::vector<std::uint8_t>{9,8,7}, "Terrain data");
  auto start = first.Read(map, 0, 4);
  Check(start.status == FetchStatus::Ok && start.bytes == std::vector<std::uint8_t>{1,2,3,4}, "First chunk");
  a.SetOnline(false);
  Check(first.Read(map, 4, 4).status == FetchStatus::Offline, "Device A offline");
  Check(second.Read(map, 0, 8).bytes == payload, "Device B independent");
  a.SetOnline(true);
  for (auto const fault : {VirtualReferenceLink::Fault::Interrupted, VirtualReferenceLink::Fault::Io,
                           VirtualReferenceLink::Fault::ShortResponse})
  {
    a.InjectNext(fault);
    auto result = first.Read(map, 4, 4);
    auto const expected = fault == VirtualReferenceLink::Fault::Interrupted ? FetchStatus::Interrupted :
        fault == VirtualReferenceLink::Fault::Io ? FetchStatus::Io : FetchStatus::InvalidResponse;
    Check(result.status == expected && result.bytes.empty(), "Failed chunk not exposed");
  }
  auto end = first.Read(map, 4, 4);
  Check(end.status == FetchStatus::Ok, "Retry range");
  start.bytes.insert(start.bytes.end(), end.bytes.begin(), end.bytes.end());
  Check(start.bytes == payload && workspace::RevisionSha256(start.bytes) == workspace::RevisionSha256(payload),
        "Complete verified object");
  a.InjectNext(VirtualReferenceLink::Fault::Corrupt);
  auto corrupt = first.Read(map, 0, 8);
  Check(corrupt.status == FetchStatus::Ok && workspace::RevisionSha256(corrupt.bytes) !=
        workspace::RevisionSha256(payload), "Length alone cannot establish integrity");
  Check(first.Read(map, 0, 8).bytes == payload, "One-shot fault");

  // Script two clients in virtual time using the real task lifecycle.
  VirtualScheduler clock;
  TaskCoordinator tasks({4,1,16});
  auto id = tasks.Submit({TaskKind::Download,8,true});
  Check(id && tasks.StartNext()->id == *id, "Download task");
  Check(clock.ScheduleAfter(1, [&] { a.SetOnline(false); }).has_value(), "Disconnect scheduled");
  Check(clock.ScheduleAfter(2, [&] {
    Check(first.Read(map,0,8).status == FetchStatus::Offline, "Offline event");
    Check(second.Read(map,0,8).status == FetchStatus::Ok, "Other device online");
    Check(tasks.Fail(*id,TaskError::Network), "Typed task failure");
  }).has_value(), "Network failure scheduled");
  Check(clock.AdvanceTo(3) == VirtualScheduler::AdvanceResult::Reached, "Scenario executed");
  Check(tasks.ReservedBytes() == 0 && tasks.Find(*id)->error == TaskError::Network, "Release after failure");
  bool duplicate = false;
  try { ReferenceGate invalid(a, std::array<ReferenceDescriptor,2>{{{map,8},{map,8}}}); }
  catch (std::invalid_argument const &) { duplicate = true; }
  Check(duplicate, "Reject duplicate catalog key");
  ReferenceGate empty(a, {});
  Check(empty.Read(map,0,1).status == FetchStatus::Denied, "Empty catalog denies all");
}
}
int main()
{
  Scenario();
  std::cout << checks << " ExploreSense virtual reference network checks passed\n";
}
