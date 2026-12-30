// SPDX-License-Identifier: GPL-3.0-or-later
#include "test_platform.hpp"

#include <algorithm>
#include <stdexcept>
#include <utility>

namespace exploresense::test
{
TestDevice::TestDevice(VirtualReferenceServer const & server,
                       std::span<api::ReferenceDescriptor const> catalog)
  : m_link(server), m_gate(m_link, catalog), m_pressure(m_clock)
{}
bool TestDevice::Restart()
{
  if (!m_clock.Reset()) return false;
  m_tasks.InterruptAll();
  // Refresh observes the changed clock epoch and revokes source sessions.
  (void)m_pressure.Status();
  m_storage.Restart();
  m_link.InjectNext(VirtualReferenceLink::Fault::None);
  return true;
}
bool TestPlatform::AddReference(api::ReferenceResource resource, std::vector<std::uint8_t> bytes)
{
  return m_server.Add(std::move(resource), std::move(bytes));
}
bool TestPlatform::AddDevice(std::string id, std::span<api::ReferenceDescriptor const> catalog)
{
  if (id.empty() || id.size() > 64 || m_devices.size() >= kMaxDevices ||
      m_devices.contains(id) ||
      !std::all_of(id.begin(), id.end(), [](char c)
      { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
               (c >= '0' && c <= '9') || c == '_' || c == '-'; }))
    return false;
  // Malformed catalog is a setup error, not a network request.
  auto device = std::make_unique<TestDevice>(m_server, catalog);
  return m_devices.emplace(std::move(id), std::move(device)).second;
}
TestDevice & TestPlatform::Device(std::string_view id)
{
  auto const it = m_devices.find(id);
  if (it == m_devices.end()) throw std::out_of_range("Unknown virtual device");
  return *it->second;
}
}  // namespace exploresense::test
