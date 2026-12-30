// SPDX-License-Identifier: GPL-3.0-or-later
#include "workspace/revision.hpp"

#include <algorithm>
#include <cstdlib>
#include <iostream>
#include <stdexcept>
#include <string>
#include <utility>

namespace
{
using namespace workspace;
using State = RevisionHistory::State;
std::size_t g_checks = 0;
void Check(bool ok, char const * message)
{
  ++g_checks;
  if (!ok)
  {
    std::cerr << "Workspace revision failure: " << message << '\n';
    std::exit(1);
  }
}
template <typename F> void Reject(F && f)
{
  try { f(); }
  catch (std::logic_error const &) { Check(true, "Rejected"); return; }
  Check(false, "Expected rejection");
}
RevisionUuid Uuid(unsigned n)
{
  RevisionUuid id{};
  id[15] = static_cast<std::uint8_t>(n);
  return id;
}
RevisionUuid Object()
{
  auto id = Uuid(1);
  id[7] = 1;
  return id;
}
RevisionBytes Text(std::string const & text) { return {text.begin(), text.end()}; }
RevisionHistory History(std::vector<Revision> records = {})
{
  return RevisionHistory(Object(), "note", std::move(records));
}
void RejectWire(RevisionBytes const & bytes)
{
  Reject([&] { Revision::Decode(RevisionSha256(bytes), bytes); });
}
void TestRevisionAndHistory()
{
  auto const a = Uuid(1), b = Uuid(2);
  auto const empty = History();
  Check(empty.GetState() == State::Empty && empty.Heads().empty(), "Empty");
  // Byte literal avoids source/execution code page differences on MSVC.
  RevisionBytes const payload{0xd0,0x97,0xd0,0xb0,0xd0,0xbc,0xd0,0xb5,0xd1,0x82,
                              0xd0,0xba,0xd0,0xb0,0x0a,0xe2,0x98,0x80};
  auto root = empty.Edit(a, false, payload);
  auto left = History({root}).Edit(a, false, Text("A"));
  auto right = History({root}).Edit(b, true, {});
  auto fork = History({right, left, root, left});
  Check(fork.GetState() == State::Conflict && fork.Heads() == RevisionIds{left.Id(), right.Id()}, "Fork");
  Check(fork.Find(root.Id()) && !fork.Find(std::string(64, '0')), "Lookup");
  Check(fork.DescendsFrom(left.Id(), root.Id()) && !fork.DescendsFrom(root.Id(), left.Id()), "Ancestry");
  Check(!fork.DescendsFrom(left.Id(), left.Id()) && !fork.DescendsFrom(left.Id(), right.Id()), "Strict ancestry");
  Reject([&] { fork.Edit(a, false, {}); });
  Reject([&] { fork.Resolve(a, {left.Id()}, false, {}); });
  auto resolved = fork.Resolve(b, fork.Heads(), false, Text("resolved"));
  auto complete = History({resolved, left, right, root});
  Check(complete.GetState() == State::Live && complete.Heads() == RevisionIds{resolved.Id()}, "Resolution");
  Check(complete.DescendsFrom(resolved.Id(), root.Id()) && complete.DescendsFrom(resolved.Id(), right.Id()), "Merge ancestors");
  Check(complete.TopologicalOrder().size() == 4 && complete.TopologicalOrder().front() == root.Id() &&
        complete.TopologicalOrder().back() == resolved.Id(), "Topological order");
  Check(complete.TopologicalOrder() == History({root, right, resolved, left}).TopologicalOrder(), "Order independence");
  auto deleted = History({root, right});
  Check(deleted.GetState() == State::Deleted, "Tombstone");
  Check(History({root, right, deleted.Edit(a, false, Text("restored"))}).GetState() == State::Live, "Restore");
  auto partial = History({right});
  Check(partial.GetState() == State::Incomplete && partial.MissingParents() == RevisionIds{root.Id()}, "Missing parent");
  Check(partial.TopologicalOrder().empty() && !partial.DescendsFrom(right.Id(), root.Id()), "Incomplete graph blocked");
  Reject([&] { partial.Edit(a, true, {}); });
  Reject([&] { partial.Resolve(a, partial.Heads(), true, {}); });
  auto mixed = History({left, root, resolved});
  Check(mixed.GetState() == State::Incomplete && mixed.MissingParents() == RevisionIds{right.Id()}, "Missing merge ancestor");
  Check(!mixed.DescendsFrom(left.Id(), root.Id()), "Incomplete graph cannot prove ownership");

  // Fixed independent ESR1 fixtures shared with Java JUnit.
  Check(root.Id() == "e3645b967051c3226b0c64475df527d1c09e5c1e6593de467add9c04cf9bceaa", "Java root fixture");
  Check(left.Id() == "ee33423f241ce5d495712c1568031bf5d535c6ad2b22c469147c59c36b6d2cd5", "Java edit fixture");
  Check(right.Id() == "f3ae058629e4a605e7484bd721f26f111c45708200c5c17d4e592c5b907e88ae", "Java tombstone fixture");
  Check(resolved.Id() == "7ee95dda19aca8ddbc731483f739bacd1e80b22ce4db51d9c3d618afc4663cdf", "Java merge fixture");
  for (auto const * revision : {&root, &left, &right, &resolved})
  {
    auto bytes = revision->Encode();
    auto decoded = Revision::Decode(revision->Id(), bytes);
    Check(decoded.Encode() == bytes && decoded.Id() == revision->Id() &&
          decoded.Object() == Object() && decoded.Author() == revision->Author() &&
          decoded.Payload() == revision->Payload() && decoded.Parents() == revision->Parents() &&
          decoded.Kind() == "note" && decoded.Deleted() == revision->Deleted(), "Canonical round trip");
    for (std::size_t i = 0; i < bytes.size(); ++i)
    {
      auto damaged = bytes;
      damaged[i] ^= 1;
      Reject([&] { Revision::Decode(revision->Id(), damaged); });
    }
  }
  auto bytes = root.Encode();
  for (std::size_t i = 0; i < bytes.size(); ++i)
    RejectWire(RevisionBytes(bytes.begin(), bytes.begin() + static_cast<std::ptrdiff_t>(i)));
  auto malformed = bytes;
  malformed[0] = 0;
  RejectWire(malformed);
  malformed = bytes;
  malformed[38] = 'N';
  RejectWire(malformed);
  malformed = bytes;
  malformed[44] = 2;
  RejectWire(malformed);
  malformed = bytes;
  malformed[43] = 129;
  RejectWire(malformed);
  malformed = bytes;
  malformed.push_back(0);
  RejectWire(malformed);
  malformed = resolved.Encode();
  // Parent fields start at 44, each 66 bytes including length.
  std::swap_ranges(malformed.begin() + 44, malformed.begin() + 110, malformed.begin() + 110);
  RejectWire(malformed);
  malformed = resolved.Encode();
  std::copy_n(malformed.begin() + 44, 66, malformed.begin() + 110);
  RejectWire(malformed);
  Reject([&] { Revision::Decode(std::string(64, '0'), bytes); });
  Reject([&] { Revision(Object(), a, "Note", {}, false, {}); });
  Reject([&] { Revision(Object(), a, "note", {"invalid"}, false, {}); });
  Reject([&] { Revision(Object(), a, "note", {}, true, Text("bad")); });
  Reject([&] { Revision(Object(), a, "note", {}, false, RevisionBytes(Revision::kMaxPayload + 1)); });
  Reject([&] { RevisionHistory(Uuid(9), "note", {root}); });
  Reject([&] { RevisionHistory(Object(), "resource", {root}); });
  Reject([&] { History(std::vector<Revision>(RevisionHistory::kMaxRecords + 1, root)); });
  RevisionIds many;
  for (unsigned i = 0; i <= Revision::kMaxParents; ++i)
    many.insert(RevisionSha256(Text(std::to_string(i))));
  Reject([&] { Revision(Object(), a, "note", many, false, {}); });
  many.erase(many.begin());
  auto maxParents = Revision(Object(), a, "note", many, false, {});
  Check(Revision::Decode(maxParents.Id(), maxParents.Encode()).Parents().size() == Revision::kMaxParents,
        "Exact parent limit");

  // Deep history is iterative rather than recursive.
  std::vector<Revision> chain;
  chain.reserve(10000);
  chain.push_back(root);
  for (unsigned i = 1; i < 10000; ++i)
    chain.emplace_back(Object(), a, "note", RevisionIds{chain.back().Id()}, false, Text(std::to_string(i)));
  auto const last = chain.back().Id();
  std::reverse(chain.begin(), chain.end());
  auto deep = History(std::move(chain));
  Check(deep.GetState() == State::Live && deep.TopologicalOrder().size() == 10000, "Maximum history depth");
  Check(deep.DescendsFrom(last, root.Id()), "Deep ancestry");
}
}  // namespace

int main()
{
  TestRevisionAndHistory();
  std::cout << g_checks << " workspace revision checks passed\n";
}
