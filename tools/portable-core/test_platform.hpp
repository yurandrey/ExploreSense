// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "virtual_scheduler.hpp"
#include "virtual_record_storage.hpp"
#include "virtual_reference_network.hpp"
#include "exploresense_api/pressure_runtime.hpp"
#include "exploresense_api/task_coordinator.hpp"

#include <memory>
#include <string_view>

namespace exploresense::test
{
// Owns the virtual adapters and real shared core components for one device.
// All calls and callbacks are serialized by the scenario. No OS services.
class TestDevice final
{
public:
  TestDevice(VirtualReferenceServer const & server, std::span<api::ReferenceDescriptor const> catalog);
  TestDevice(TestDevice const &) = delete;
  TestDevice & operator=(TestDevice const &) = delete;

  api::IClock const & Clock() const { return m_clock; }
  api::IEventScheduler & Scheduler() { return m_clock; }
  api::IRecordStorage & Storage() { return m_storage; }
  api::IReferenceTransport & Network() { return m_gate; }
  api::IPressureCore & Pressure() { return m_pressure; }
  api::IPressureIngress & Sensors() { return m_pressure; }
  api::IMeasurementIngress & Measurements() { return m_pressure; }
  api::IMeasurementCore & MeasurementCore() { return m_pressure; }
  api::ITaskCore & Tasks() { return m_tasks; }
  api::TaskCoordinator & Executor() { return m_tasks; }

  VirtualScheduler::AdvanceResult AdvanceTo(std::int64_t targetNs, std::size_t budget = 4096)
  { return m_clock.AdvanceTo(targetNs, budget); }
  void SetUtc(std::int64_t utcMs) { m_clock.SetUtc(utcMs); }
  void SetOnline(bool online) { m_link.SetOnline(online); }
  void InjectNetworkFault(VirtualReferenceLink::Fault fault) { m_link.InjectNext(fault); }
  void InjectStorageFault(VirtualRecordStorage::Fault fault) { m_storage.InjectNext(fault); }

  // Model restart between callbacks. Pending work stops, committed records
  // survive, sensor sessions are revoked. Unfinished task snapshots remain
  // as interrupted diagnostics; this is not persistent task recovery.
  // Physical link availability remains unchanged.
  bool Restart();
private:
  VirtualRecordStorage m_storage;
  VirtualReferenceLink m_link;
  api::ReferenceGate m_gate;
  VirtualScheduler m_clock;
  api::PressureRuntime m_pressure;
  api::TaskCoordinator m_tasks;
};

class TestPlatform final
{
public:
  static constexpr std::size_t kMaxDevices = 16;
  TestPlatform() = default;
  TestPlatform(TestPlatform const &) = delete;
  TestPlatform & operator=(TestPlatform const &) = delete;

  bool AddReference(api::ReferenceResource resource, std::vector<std::uint8_t> bytes);
  bool AddDevice(std::string id, std::span<api::ReferenceDescriptor const> catalog);
  TestDevice & Device(std::string_view id);
private:
  // Server outlives the device links. No removal or dangling device references.
  VirtualReferenceServer m_server;
  std::map<std::string, std::unique_ptr<TestDevice>, std::less<>> m_devices;
};
}  // namespace exploresense::test
