// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <map>
#include <set>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace workspace
{
using RevisionUuid = std::array<std::uint8_t, 16>;
using RevisionBytes = std::vector<std::uint8_t>;
using RevisionIds = std::set<std::string>;

bool ValidRevisionHash(std::string_view text);
std::string RevisionSha256(std::span<std::uint8_t const> bytes);

// Immutable canonical ESR1 envelope. SHA-256 identifies content; it is not
// an author signature. The caller must enforce trusted workspace membership.
class Revision
{
public:
  static constexpr std::size_t kMaxPayload = 16 * 1024 * 1024;
  static constexpr std::size_t kMaxParents = 128;
  static constexpr std::size_t kMaxEncoded = kMaxPayload + 16384;

  Revision(RevisionUuid object, RevisionUuid author, std::string kind,
           RevisionIds parents, bool deleted, RevisionBytes payload);
  RevisionUuid const & Object() const { return m_object; }
  RevisionUuid const & Author() const { return m_author; }
  std::string const & Kind() const { return m_kind; }
  RevisionIds const & Parents() const { return m_parents; }
  bool Deleted() const { return m_deleted; }
  RevisionBytes const & Payload() const { return m_payload; }
  std::string const & Id() const { return m_id; }

  RevisionBytes Encode() const;
  static Revision Decode(std::string_view expectedId, std::span<std::uint8_t const> bytes);

private:
  RevisionUuid m_object;
  RevisionUuid m_author;
  std::string m_kind;
  RevisionIds m_parents;
  bool m_deleted;
  RevisionBytes m_payload;
  std::string m_id;
};

// Per-object history. Missing parents and invalid graph topology fail closed.
// No timestamps, filesystem operations or network access.
class RevisionHistory
{
public:
  enum class State { Empty, Incomplete, Live, Deleted, Conflict };
  static constexpr std::size_t kMaxRecords = 10000;
  RevisionHistory(RevisionUuid object, std::string kind, std::vector<Revision> revisions);
  State GetState() const { return m_state; }
  RevisionIds const & Heads() const { return m_heads; }
  RevisionIds const & MissingParents() const { return m_missing; }
  // Parent-before-child; empty for incomplete history.
  std::vector<std::string> const & TopologicalOrder() const { return m_order; }
  Revision const * Find(std::string const & id) const;
  bool DescendsFrom(std::string const & descendant, std::string const & ancestor) const;
  Revision Edit(RevisionUuid author, bool deleted, RevisionBytes payload) const;
  Revision Resolve(RevisionUuid author, RevisionIds const & reviewedHeads,
                   bool deleted, RevisionBytes payload) const;

private:
  RevisionUuid m_object;
  std::string m_kind;
  std::map<std::string, Revision> m_records;
  RevisionIds m_heads;
  RevisionIds m_missing;
  std::vector<std::string> m_order;
  State m_state = State::Empty;
};
}  // namespace workspace
