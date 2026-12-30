// SPDX-License-Identifier: GPL-3.0-or-later
#include "../portable-core/virtual_scheduler.hpp"
#include "exploresense_api/pressure_runtime.hpp"
#include "exploresense_api/task_coordinator.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <stdexcept>
#include <vector>

namespace
{
using namespace exploresense::api;
using exploresense::test::VirtualScheduler;
using Result = VirtualScheduler::AdvanceResult;
unsigned checks = 0;
void Check(bool ok, char const * message)
{
  ++checks;
  if (!ok) { std::cerr << "Virtual scheduler failure: " << message << '\n'; std::exit(1); }
}
constexpr std::int64_t second = 1000000000;
void Lifecycle()
{
  VirtualScheduler s(4);
  IClock & clock = s;
  IEventScheduler & queue = s;
  std::vector<int> order;
  auto a = queue.ScheduleAfter(10, [&] {
    order.push_back(1);
    Check(clock.Read().monotonicNs == 11, "Exact deadline");
    Check(s.AdvanceTo(11) == Result::Busy && !s.Reset(), "No reentry");
    Check(queue.ScheduleAfter(0, [&] { order.push_back(3); }).has_value(), "Schedule from callback");
  });
  auto b = queue.ScheduleAfter(10, [&] { order.push_back(2); });
  auto c = queue.ScheduleAfter(20, [&] { order.push_back(9); });
  auto d = queue.ScheduleAfter(5, [&] { order.push_back(0); });
  Check(a && b && c && d && !queue.ScheduleAfter(0, [] {}), "Queue bounded");
  Check(!queue.ScheduleAfter(-1, [] {}) && !queue.ScheduleAfter(0, {}), "Invalid schedule");
  Check(order.empty(), "Never inline");
  Check(queue.CancelEvent(*c) && !queue.CancelEvent(*c), "Cancellation");
  Check(s.AdvanceTo(11, 2) == Result::BudgetExhausted, "Bounded dispatch");
  Check(order == std::vector<int>{0, 1} && s.Pending() == 2, "Deterministic partial execution");
  Check(s.AdvanceTo(11) == Result::Reached && order == std::vector<int>{0, 1, 2, 3}, "Equal deadlines FIFO");
  Check(s.AdvanceTo(10) == Result::Invalid && s.AdvanceTo(11, 0) == Result::Invalid, "Invalid advance");
  Check(!queue.CancelEvent(*a) && !queue.CancelEvent(*b), "Consumed IDs");
  auto old = queue.ScheduleAfter(1, [] {});
  Check(old && s.Reset() && clock.Read().epoch == 2 && s.Pending() == 0, "Epoch reset");
  auto fresh = queue.ScheduleAfter(0, [] {});
  Check(fresh && *fresh > *old && !queue.CancelEvent(*old), "No ID reuse");
  Check(s.AdvanceTo(1) == Result::Reached, "Zero delay");
  Check(s.AdvanceTo(500001) == Result::Reached && clock.Read().utcMs == 0, "Fractional UTC");
  Check(s.AdvanceTo(1000001) == Result::Reached && clock.Read().utcMs == 1, "Fraction carried");
  s.SetUtc(-123);
  Check(s.AdvanceTo(2000001) == Result::Reached && clock.Read().utcMs == -122, "UTC jump independent");
  auto bad = queue.ScheduleAfter(0, [] { throw std::runtime_error("injected"); });
  auto next = queue.ScheduleAfter(0, [&] { order.push_back(4); });
  Check(bad && next, "Fault scheduling");
  bool caught = false;
  try { s.AdvanceTo(2000001); }
  catch (std::runtime_error const &) { caught = true; }
  Check(caught && s.Pending() == 1 && !queue.CancelEvent(*bad), "Fault consumed, remainder intact");
  Check(s.AdvanceTo(2000001) == Result::Reached && order.back() == 4, "Resume after exception");
  s.SetUtc(std::numeric_limits<std::int64_t>::max());
  Check(s.AdvanceTo(3000001) == Result::Invalid && clock.Read().monotonicNs == 2000001,
        "UTC overflow blocked");
  s.SetUtc(0);
  Check(!queue.ScheduleAfter(std::numeric_limits<std::int64_t>::max(), [] {}), "Deadline overflow");
  Check(!s.Reset(0), "Invalid reset");
}
void Scenario()
{
  VirtualScheduler s;
  IEventScheduler & scheduler = s;
  PressureRuntime sensor(s);
  IPressureCore & ui = sensor;
  IPressureIngress & ingress = sensor;
  TaskCoordinator tasks({4, 1, 100});
  auto source = ingress.Attach({"simulated", SourceKind::Simulated});
  Check(source && ui.Select(source), "Sensor session");
  auto task = tasks.Submit({TaskKind::Terrain, 100, true});
  Check(task && tasks.StartNext()->id == *task, "Worker starts");
  // Deliberately schedule a cancellation before the worker's commit event.
  Check(scheduler.ScheduleAfter(2 * second, [&] {
    Check(tasks.Cancel(*task), "Cancellation requested");
  }).has_value(), "Cancel event scheduled");
  Check(scheduler.ScheduleAfter(3 * second, [&] {
    Check(!tasks.BeginCommit(*task) && tasks.ReservedBytes() == 100, "Commit blocked");
    Check(tasks.AcknowledgeCancelled(*task), "Worker acknowledges");
  }).has_value(), "Worker scheduled");
  for (int i = 0; i < 5; ++i)
    Check(scheduler.ScheduleAfter(second * i, [&, i] {
      auto const now = s.Read();
      auto const p = 101325.0 * std::pow(1.0 - 2.0 * i / 44330.0, 5.255);
      Check(ingress.Offer(*source, {now.epoch, now.monotonicNs, p, std::nullopt}) ==
            IngressResult::Accepted, "Virtual pressure through production API");
    }).has_value(), "Sensor scheduled");
  Check(s.AdvanceTo(4 * second + 1) == Result::Reached, "Virtual scenario executed");
  auto status = ui.Status();
  Check(status.verticalSpeedMps && std::abs(*status.verticalSpeedMps - 2.0) < 0.03, "Production estimator");
  Check(tasks.Find(*task)->state == TaskState::Cancelled && tasks.ReservedBytes() == 0, "Task completed");
  Check(s.AdvanceTo(8 * second + 1) == Result::Reached && ui.Status().pressure &&
        !ui.Status().verticalSpeedMps, "Freshness separation");
  auto future = scheduler.ScheduleAfter(second, [&] { Check(false, "Old epoch callback"); });
  Check(future && s.Reset() && !ui.Status().selected, "Reset clears sensor epoch");
  Check(s.AdvanceTo(2 * second) == Result::Reached, "No stale callbacks");
  // Zero-delay loop cannot monopolize the test runner.
  std::function<void()> loop;
  loop = [&] { Check(scheduler.ScheduleAfter(0, loop).has_value(), "Loop scheduled"); };
  Check(scheduler.ScheduleAfter(0, loop).has_value(), "Start loop");
  Check(s.AdvanceTo(2 * second, 10) == Result::BudgetExhausted && s.Pending() == 1, "Loop budget");
  Check(s.Reset() && s.Pending() == 0, "Clear loop before captured objects expire");
}
}
int main()
{
  Lifecycle();
  Scenario();
  std::cout << checks << " ExploreSense virtual scheduler checks passed\n";
}
