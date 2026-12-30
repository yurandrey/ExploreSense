// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <map>
#include <optional>
#include <span>
#include <string>
#include <vector>

namespace exploresense::api
{
// Only read-only reference resources. Not a general HTTP client, sync
// provider, A-GPS service or external-sensor transport.
enum class ReferenceKind { Map, MapMetadata, Terrain, Imagery, Weather };
struct ReferenceResource
{
  ReferenceKind kind;
  std::string provider;
  std::string key;
  bool operator==(ReferenceResource const &) const = default;
  bool operator<(ReferenceResource const & other) const;
};
struct ReferenceDescriptor
{
  ReferenceResource resource;
  std::uint64_t size;
};
enum class FetchStatus { Ok, Denied, InvalidRange, Offline, Missing, Interrupted, Io, InvalidResponse };
struct FetchResult
{
  FetchStatus status;
  std::vector<std::uint8_t> bytes;
};
inline constexpr std::size_t kMaxReferenceChunk = 1024 * 1024;

// Serialized bounded read. Ok returns exactly count bytes; failures return
// none. Offsets refer to an immutable/versioned resource. No URLs, arbitrary
// headers, credentials, POST body or user-generated data in this contract.
// Call on a worker (a real provider may block); cancellation/timeout and
// actual HTTPS/redirect/endpoint enforcement belong to real adapters.
class IReferenceTransport
{
public:
  virtual ~IReferenceTransport() = default;
  virtual FetchResult Read(ReferenceResource const & resource, std::uint64_t offset,
                           std::size_t count) = 0;
};

// Construct only from trusted provider configuration/validated catalog, never
// directly from UI input or an untrusted request. This is capability-level
// authorization, not endpoint verification or authenticity of the catalog.
// No mutable allow-all switch. Unregistered keys fail closed.
class ReferenceGate final : public IReferenceTransport
{
public:
  static constexpr std::size_t kMaxResources = 65536;
  ReferenceGate(IReferenceTransport & transport, std::span<ReferenceDescriptor const> catalog);
  FetchResult Read(ReferenceResource const & resource, std::uint64_t offset,
                   std::size_t count) override;

  // Exact immutable size from the authorized catalog, not user input.
  std::optional<std::uint64_t> SizeOf(ReferenceResource const & resource) const;

private:
  IReferenceTransport & m_transport;
  std::map<ReferenceResource, std::uint64_t> m_catalog;
};

bool ValidReferenceResource(ReferenceResource const & resource);
}  // namespace exploresense::api
