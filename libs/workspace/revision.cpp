// SPDX-License-Identifier: GPL-3.0-or-later
#include "workspace/revision.hpp"
#include "portable_hash/sha256.hpp"

#include <algorithm>
#include <deque>
#include <stdexcept>
#include <utility>

namespace workspace
{
namespace
{
bool ValidKind(std::string_view value)
{
  if (value.empty() || value.size() > 32 || value.front() < 'a' || value.front() > 'z')
    return false;
  return std::all_of(value.begin(), value.end(), [](char c)
  {
    return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
  });
}

void Put(RevisionBytes & out, std::uint32_t value, unsigned count)
{
  for (unsigned i = count; i > 0; --i)
    out.push_back(static_cast<std::uint8_t>(value >> ((i - 1) * 8)));
}

void PutAscii(RevisionBytes & out, std::string const & text)
{
  Put(out, static_cast<std::uint32_t>(text.size()), 2);
  out.insert(out.end(), text.begin(), text.end());
}

class Reader
{
public:
  explicit Reader(std::span<std::uint8_t const> data) : m_data(data) {}
  std::span<std::uint8_t const> Take(std::size_t size)
  {
    if (size > m_data.size())
      throw std::invalid_argument("Truncated revision");
    auto result = m_data.first(size);
    m_data = m_data.subspan(size);
    return result;
  }
  std::uint32_t Get(unsigned count)
  {
    std::uint32_t result = 0;
    for (auto byte : Take(count))
      result = (result << 8) | byte;
    return result;
  }
  RevisionUuid Uuid()
  {
    RevisionUuid id{};
    auto bytes = Take(id.size());
    std::copy(bytes.begin(), bytes.end(), id.begin());
    return id;
  }
  std::string Ascii(std::size_t limit)
  {
    auto const size = Get(2);
    if (size > limit)
      throw std::invalid_argument("Revision field limit");
    auto const bytes = Take(size);
    return std::string(bytes.begin(), bytes.end());
  }
  std::size_t Remaining() const { return m_data.size(); }
private:
  std::span<std::uint8_t const> m_data;
};
}  // namespace

bool ValidRevisionHash(std::string_view text)
{
  return text.size() == 64 && std::all_of(text.begin(), text.end(), [](char c)
  {
    return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
  });
}

std::string RevisionSha256(std::span<std::uint8_t const> bytes)
{
  constexpr char hex[] = "0123456789abcdef";
  auto const digest = portable_hash::Sha256(bytes);
  std::string result;
  result.reserve(64);
  for (auto byte : digest)
  {
    result.push_back(hex[byte >> 4]);
    result.push_back(hex[byte & 15]);
  }
  return result;
}

Revision::Revision(RevisionUuid object, RevisionUuid author, std::string kind,
                   RevisionIds parents, bool deleted, RevisionBytes payload)
  : m_object(object), m_author(author), m_kind(std::move(kind)), m_parents(std::move(parents)),
    m_deleted(deleted), m_payload(std::move(payload))
{
  if (!ValidKind(m_kind) || m_parents.size() > kMaxParents ||
      m_payload.size() > kMaxPayload || (m_deleted && !m_payload.empty()))
    throw std::invalid_argument("Invalid revision");
  for (auto const & parent : m_parents)
    if (!ValidRevisionHash(parent))
      throw std::invalid_argument("Invalid parent ID");
  m_id = RevisionSha256(Encode());
}

RevisionBytes Revision::Encode() const
{
  RevisionBytes out;
  out.reserve(45 + m_kind.size() + 66 * m_parents.size() + m_payload.size());
  Put(out, 0x45535231, 4);
  out.insert(out.end(), m_object.begin(), m_object.end());
  out.insert(out.end(), m_author.begin(), m_author.end());
  PutAscii(out, m_kind);
  Put(out, static_cast<std::uint32_t>(m_parents.size()), 2);
  for (auto const & parent : m_parents)
    PutAscii(out, parent);
  Put(out, m_deleted ? 1u : 0u, 1);
  Put(out, static_cast<std::uint32_t>(m_payload.size()), 4);
  out.insert(out.end(), m_payload.begin(), m_payload.end());
  return out;
}

Revision Revision::Decode(std::string_view expectedId, std::span<std::uint8_t const> bytes)
{
  if (!ValidRevisionHash(expectedId) || bytes.size() > kMaxEncoded ||
      RevisionSha256(bytes) != expectedId)
    throw std::invalid_argument("Revision checksum mismatch");
  Reader reader(bytes);
  if (reader.Get(4) != 0x45535231)
    throw std::invalid_argument("Unknown revision format");
  auto const object = reader.Uuid();
  auto const author = reader.Uuid();
  auto kind = reader.Ascii(32);
  auto const count = reader.Get(2);
  if (count > kMaxParents)
    throw std::invalid_argument("Parent limit");
  RevisionIds parents;
  std::string previous;
  for (std::uint32_t i = 0; i < count; ++i)
  {
    auto parent = reader.Ascii(64);
    if (!ValidRevisionHash(parent) || (!previous.empty() && parent <= previous))
      throw std::invalid_argument("Noncanonical parents");
    previous = parent;
    parents.insert(std::move(parent));
  }
  auto const deleted = reader.Get(1);
  auto const length = reader.Get(4);
  if (deleted > 1 || length > kMaxPayload || length != reader.Remaining() ||
      (deleted != 0 && length != 0))
    throw std::invalid_argument("Invalid revision payload");
  auto const content = reader.Take(length);
  Revision revision(object, author, std::move(kind), std::move(parents), deleted != 0,
                    RevisionBytes(content.begin(), content.end()));
  if (revision.Id() != expectedId)
    throw std::invalid_argument("Noncanonical revision");
  return revision;
}

RevisionHistory::RevisionHistory(RevisionUuid object, std::string kind, std::vector<Revision> revisions)
  : m_object(object), m_kind(std::move(kind))
{
  if (!ValidKind(m_kind) || revisions.size() > kMaxRecords)
    throw std::invalid_argument("Invalid history");
  for (auto & revision : revisions)
  {
    if (revision.Object() != m_object || revision.Kind() != m_kind)
      throw std::invalid_argument("Wrong object history");
    // Same content ID denotes the same canonical record. Repeated deliveries
    // are idempotent. Copy the key before moving its owning record.
    auto id = revision.Id();
    m_records.try_emplace(std::move(id), std::move(revision));
  }
  if (m_records.empty())
    return;

  std::map<std::string, std::size_t> remaining;
  std::map<std::string, std::vector<std::string>> children;
  for (auto const & [id, revision] : m_records)
  {
    m_heads.insert(id);
    remaining.emplace(id, revision.Parents().size());
  }
  for (auto const & [id, revision] : m_records)
    for (auto const & parent : revision.Parents())
    {
      m_heads.erase(parent);
      if (!m_records.contains(parent))
        m_missing.insert(parent);
      else
        children[parent].push_back(id);
    }

  if (!m_missing.empty())
  {
    m_state = State::Incomplete;
    return;
  }
  std::deque<std::string> ready;
  for (auto const & [id, count] : remaining)
    if (count == 0)
      ready.push_back(id);
  while (!ready.empty())
  {
    auto id = std::move(ready.front());
    ready.pop_front();
    auto const found = children.find(id);
    if (found != children.end())
      for (auto const & child : found->second)
        if (--remaining.at(child) == 0)
          ready.push_back(child);
    m_order.push_back(std::move(id));
  }
  if (m_order.size() != m_records.size() || m_heads.empty())
  {
    m_order.clear();
    m_state = State::Incomplete;
    return;
  }
  m_state = m_heads.size() > 1 ? State::Conflict :
            m_records.at(*m_heads.begin()).Deleted() ? State::Deleted : State::Live;
}

Revision const * RevisionHistory::Find(std::string const & id) const
{
  auto const it = m_records.find(id);
  return it == m_records.end() ? nullptr : &it->second;
}

bool RevisionHistory::DescendsFrom(std::string const & descendant, std::string const & ancestor) const
{
  if (m_state == State::Incomplete || descendant == ancestor || !Find(descendant) || !Find(ancestor))
    return false;
  std::vector<std::string> pending{descendant};
  RevisionIds seen{descendant};
  while (!pending.empty())
  {
    auto id = std::move(pending.back());
    pending.pop_back();
    for (auto const & parent : m_records.at(id).Parents())
    {
      if (parent == ancestor)
        return true;
      if (seen.insert(parent).second)
        pending.push_back(parent);
    }
  }
  return false;
}

Revision RevisionHistory::Edit(RevisionUuid author, bool deleted, RevisionBytes payload) const
{
  if (m_state == State::Incomplete || m_state == State::Conflict)
    throw std::logic_error("History needs reconciliation");
  return Revision(m_object, author, m_kind, m_heads, deleted, std::move(payload));
}

Revision RevisionHistory::Resolve(RevisionUuid author, RevisionIds const & reviewedHeads,
                                  bool deleted, RevisionBytes payload) const
{
  if (m_state != State::Conflict || reviewedHeads != m_heads)
    throw std::logic_error("Conflict changed or incomplete");
  return Revision(m_object, author, m_kind, m_heads, deleted, std::move(payload));
}
}  // namespace workspace
