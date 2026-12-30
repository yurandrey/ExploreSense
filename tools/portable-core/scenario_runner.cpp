// SPDX-License-Identifier: GPL-3.0-or-later
#include "scenario_runner.hpp"

#include "workspace/revision.hpp"

#include <array>
#include <cmath>
#include <stdexcept>

namespace exploresense::test
{
namespace
{
using namespace api;
void Require(bool condition, char const * message)
{
  if (!condition) throw std::runtime_error(message);
}
constexpr std::int64_t second = 1000000000;
}
ScenarioResult RunScenario(TestPlatform & platform, std::span<ScenarioStep const> steps)
{
  if (steps.empty() || steps.size() > 4096)
    return {false, 0, "setup", "Invalid step count"};
  // Validate entire script before executing anything.
  for (auto const & step : steps)
    if (step.name.empty() || step.name.size() > 128 || !step.action)
      return {false, 0, "setup", "Invalid step"};
  ScenarioResult result;
  for (auto const & step : steps)
  {
    try { step.action(platform); }
    catch (std::exception const & e)
    {
      result.failedStep = step.name;
      result.error = e.what();
      return result;
    }
    catch (...)
    {
      result.failedStep = step.name;
      result.error = "Unknown exception";
      return result;
    }
    ++result.completed;
  }
  result.passed = true;
  return result;
}

ScenarioResult RunMultiDeviceScenario()
{
  TestPlatform platform;
  using namespace workspace;
  RevisionUuid object{}, author{};
  object[0] = 1;
  author[0] = 2;
  Revision first(object, author, "note", {}, false, {1,2,3});
  RevisionHistory history(object, "note", {first});
  auto const edit = history.Edit(author, false, {4,5,6});
  auto const oldBytes = first.Encode();
  auto const newBytes = edit.Encode();
  ReferenceResource const map{ReferenceKind::Map, "fixture", "region_v1"};
  std::array<ReferenceDescriptor, 1> const catalog{{{map, 4}}};
  std::optional<SourceToken> oldSource;
  std::optional<TaskId> active, queued;
  std::optional<RecordVersion> initialVersion;
  auto const steps = std::array<ScenarioStep, 8>{{
    {"setup devices", [&](TestPlatform & p) {
      Require(p.AddReference(map,{1,2,3,4}),"Reference fixture");
      Require(p.AddDevice("phone",catalog) && p.AddDevice("pc",catalog),"Devices");
      Require(!p.AddDevice("phone",catalog),"Duplicate rejected");
    }},
    {"save note and start operations", [&](TestPlatform & p) {
      auto & phone = p.Device("phone");
      auto result = phone.Storage().ReplaceRecord("note",0,oldBytes);
      Require(result.status == RecordStatus::Ok && result.version.has_value(),"Initial note");
      initialVersion = result.version;
      Require(p.Device("pc").Storage().ReadRecord("note").status == RecordStatus::Missing,"Private storage");
      active = phone.Executor().Submit({TaskKind::Download,10,true});
      queued = phone.Executor().Submit({TaskKind::Sync,10,false});
      auto started = phone.Executor().StartNext();
      Require(active && queued && started && started->id == *active,"Active operation");
      oldSource = phone.Sensors().Attach({"barometer",SourceKind::Simulated});
      Require(oldSource && phone.Pressure().Select(oldSource),"Sensor attached");
    }},
    {"simulate sensor timeline", [&](TestPlatform & p) {
      auto & phone = p.Device("phone");
      for (int i = 0; i < 5; ++i)
        Require(phone.Scheduler().ScheduleAfter(second*i,[&, i] {
          auto const now = phone.Clock().Read();
          auto const value = 101325.0 * std::pow(1.0 - 2.0*i/44330.0,5.255);
          Require(phone.Sensors().Offer(*oldSource,{now.epoch,now.monotonicNs,value,std::nullopt}) ==
                  IngressResult::Accepted,"Pressure input");
        }).has_value(),"Scheduled input");
      Require(phone.AdvanceTo(4*second+1) == VirtualScheduler::AdvanceResult::Reached,"Sensor timeline");
      auto const status = phone.Pressure().Status();
      Require(status.verticalSpeedMps && std::abs(*status.verticalSpeedMps-2.0)<0.03,"Vertical speed");
      Require(p.Device("pc").Clock().Read().monotonicNs == 1,"Independent clock");
    }},
    {"lose network and interrupt note publication", [&](TestPlatform & p) {
      auto & phone = p.Device("phone");
      phone.SetOnline(false);
      Require(phone.Network().Read(map,0,4).status == FetchStatus::Offline,"Phone offline");
      Require(p.Device("pc").Network().Read(map,0,4).status == FetchStatus::Ok,"PC online");
      phone.InjectStorageFault(VirtualRecordStorage::Fault::AfterPublishUnknown);
      auto result = phone.Storage().ReplaceRecord("note",*initialVersion,newBytes);
      Require(result.status == RecordStatus::UnknownOutcome,"Uncertain publication");
      Require(phone.Scheduler().ScheduleAfter(second,[]{ throw std::runtime_error("Stale callback"); }).has_value(),
              "Pending work");
    }},
    {"restart phone", [&](TestPlatform & p) {
      auto & phone = p.Device("phone");
      Require(phone.Restart(),"Restart");
      Require(phone.Clock().Read().epoch == 2 && !phone.Pressure().Status().selected,"New epoch");
      Require(phone.Executor().ActiveCount() == 0 && phone.Executor().ReservedBytes() == 0,"No active reservations");
      for (auto id : {*active,*queued})
      {
        auto snapshot = phone.Executor().Find(id);
        Require(snapshot && snapshot->state == TaskState::Failed && snapshot->error == TaskError::Interrupted,
                "Interrupted task");
      }
      Require(phone.AdvanceTo(2*second) == VirtualScheduler::AdvanceResult::Reached,"No stale callbacks");
      Require(phone.Network().Read(map,0,4).status == FetchStatus::Offline,"Link remains offline");
    }},
    {"reconcile persisted revision", [&](TestPlatform & p) {
      auto & phone = p.Device("phone");
      auto result = phone.Storage().ReadRecord("note");
      Require(result.status == RecordStatus::Ok && result.record &&
              result.record->version > *initialVersion,"Version recovered");
      Require(Revision::Decode(edit.Id(),result.record->bytes).Id() == edit.Id(),"Real revision integrity");
      Require(phone.Storage().ReplaceRecord("note",*initialVersion,oldBytes).status == RecordStatus::Conflict,
              "Old write rejected");
    }},
    {"recover connections", [&](TestPlatform & p) {
      auto & phone = p.Device("phone");
      phone.SetOnline(true);
      Require(phone.Network().Read(map,0,4).bytes == std::vector<std::uint8_t>{1,2,3,4},"Reference download");
      auto source = phone.Sensors().Attach({"barometer",SourceKind::Simulated});
      Require(source && *source != *oldSource && phone.Pressure().Select(source),"Reattached sensor");
      auto const now = phone.Clock().Read();
      PressureSample sample{now.epoch,now.monotonicNs,101325.0,std::nullopt};
      Require(phone.Sensors().Offer(*oldSource,sample) == IngressResult::UnknownSource,"Old source rejected");
      Require(phone.Sensors().Offer(*source,sample) == IngressResult::Accepted,"New source accepted");
      auto id = phone.Executor().Submit({TaskKind::Download,10,true});
      auto started = phone.Executor().StartNext();
      Require(id && *id > *queued && started && started->id == *id && phone.Executor().Succeed(*id),
              "New task after restart");
    }},
    {"verify other device unchanged", [&](TestPlatform & p) {
      auto & pc = p.Device("pc");
      Require(pc.Clock().Read().epoch == 1 && pc.Tasks().Tasks().empty() &&
              pc.Storage().ReadRecord("note").status == RecordStatus::Missing,"Independent state");
    }}
  }};
  return RunScenario(platform, steps);
}
}  // namespace exploresense::test
