// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "exploresense_api/resource_package.hpp"
#include <functional>

namespace exploresense::api
{
// Exact-read/append callbacks: throw on short read/write, no borrowed
// buffer may outlive the call. Caller owns immutable input leases and
// destination staging. No OS paths or extraction in the portable layer.
using PackageReadAt=std::function<void(std::uint64_t,std::span<std::uint8_t>)>;
using PackageAppend=std::function<void(std::span<std::uint8_t const>)>;
using PackageResourceRead=std::function<void(std::size_t,std::uint64_t,std::span<std::uint8_t>)>;
inline constexpr std::size_t kPackageTransferChunk=64*1024;

// Exact logical archive length including manifest, headers and footer.
// No resource reads. Useful for free-space and filesystem-size review.
std::uint64_t ResourceZipSize(ResourcePackage const & package);

// Always ZIP64, stored entries, signed 64-bit data descriptors,
// canonical local and central headers. Write to a fresh staged output;
// any exception means discard the incomplete output, never publish it.
std::uint64_t WriteResourceZip(ResourcePackage const & package,
    PackageResourceRead const & read,PackageAppend const & append,std::stop_token stop={});

class ResourceZip
{
public:
  // Read a strict ESPM1 ZIP64 profile, not a general ZIP extractor.
  // Validate complete structure and manifest, but payloads are not
  // verified until CopyVerified/VerifyAll. Reader must remain immutable.
  static ResourceZip Open(std::uint64_t size,PackageReadAt read,std::stop_token stop={});
  ResourcePackage const & Manifest() const { return m_package; }
  // Writes untrusted bytes to a private stage. Only successful return
  // permits subsequent resource-specific validation and publication.
  // No visible output may be committed by the callback.
  void CopyVerified(std::size_t index,PackageAppend const & append,std::stop_token stop={}) const;
  void VerifyAll(std::stop_token stop={}) const;
private:
  struct Entry {std::uint64_t offset,size;std::uint32_t crc;};
  ResourcePackage m_package;
  PackageReadAt m_read;
  std::vector<Entry> m_entries;
};
} // namespace exploresense::api
