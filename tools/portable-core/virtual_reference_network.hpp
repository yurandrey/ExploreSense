// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "exploresense_api/reference_network.hpp"

#include <map>

namespace exploresense::test
{
// Immutable test fixtures, no socket or real HTTP. Shared by independent
// client links. A fixture cannot be overwritten at the same versioned key.
class VirtualReferenceServer
{
public:
  bool Add(api::ReferenceResource resource, std::vector<std::uint8_t> bytes);
  api::FetchResult Read(api::ReferenceResource const & resource, std::uint64_t offset,
                        std::size_t count) const;
private:
  std::map<api::ReferenceResource, std::vector<std::uint8_t>> m_resources;
  std::size_t m_bytes = 0;
};
class VirtualReferenceLink final : public api::IReferenceTransport
{
public:
  enum class Fault { None, Interrupted, Io, ShortResponse, Corrupt };
  explicit VirtualReferenceLink(VirtualReferenceServer const & server) : m_server(server) {}
  void SetOnline(bool online) { m_online = online; }
  void InjectNext(Fault fault) { m_fault = fault; }
  std::uint64_t Attempts() const { return m_attempts; }
  api::FetchResult Read(api::ReferenceResource const & resource, std::uint64_t offset,
                        std::size_t count) override;
private:
  VirtualReferenceServer const & m_server;
  bool m_online = true;
  Fault m_fault = Fault::None;
  std::uint64_t m_attempts = 0;
};
}  // namespace exploresense::test
