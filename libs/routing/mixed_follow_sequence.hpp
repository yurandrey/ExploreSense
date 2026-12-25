#pragma once

#include <cstddef>
#include <cstdint>
#include <limits>
#include <optional>
#include <utility>
#include <vector>

namespace routing
{
enum class RouterType;

// Owner-thread coordinator for a journey. It never mutates RoutingSession or starts a router.
// Every asynchronous event must carry the token issued for its own leg attempt.
class MixedFollowSequence
{
public:
  enum class Phase
  {
    AwaitingLeg, Preparing, Ready, Following, Manual, AwaitingTransition, Failed, Finished, Cancelled
  };
  struct Leg
  {
    RouterType m_mode;
    bool m_manual;
    bool m_isConnection = false;
    size_t m_sourceLeg = 0;
  };
  struct Token
  {
    uint64_t m_session;
    uint64_t m_attempt;
    size_t m_leg;
    bool operator==(Token const & rhs) const
    {
      return m_session == rhs.m_session && m_attempt == rhs.m_attempt && m_leg == rhs.m_leg;
    }
  };
  struct Request
  {
    Token m_token;
    Leg m_leg;
  };

  static std::optional<MixedFollowSequence> Create(uint64_t session, std::vector<Leg> legs)
  {
    if (session == 0 || legs.empty() || legs.size() > static_cast<size_t>(std::numeric_limits<int32_t>::max()))
      return std::nullopt;
    return MixedFollowSequence(session, std::move(legs));
  }

  Phase GetPhase() const { return m_phase; }
  size_t GetLegIndex() const { return m_index; }
  size_t GetLegCount() const { return m_legs.size(); }
  uint64_t GetActiveRouteId() const { return m_routeId; }
  Token GetToken() const { return CurrentToken(); }
  Leg GetLeg() const { return m_legs[m_index]; }

  // Re-evaluate only the boundary immediately after the active road leg.
  // Never change a completed step or its token; a future connector has no issued token.
  bool UpdateNextConnection(Token token, std::optional<Leg> connection)
  {
    if (m_phase != Phase::Following || !(token == CurrentToken()) ||
        m_legs[m_index].m_isConnection || m_legs[m_index].m_manual)
      return false;
    size_t const next = m_index + 1;
    bool const exists = next < m_legs.size() && m_legs[next].m_isConnection;
    if (connection)
    {
      if (!connection->m_manual || !connection->m_isConnection ||
          connection->m_sourceLeg != m_legs[m_index].m_sourceLeg ||
          next + (exists ? 1 : 0) >= m_legs.size())
        return false;
      if (exists)
        m_legs[next] = *connection;
      else
      {
        if (m_legs.size() >= static_cast<size_t>(std::numeric_limits<int32_t>::max())) return false;
        m_legs.insert(m_legs.begin() + next, *connection);
      }
    }
    else if (exists)
      m_legs.erase(m_legs.begin() + next);
    return true;
  }

  std::optional<Request> BeginLeg()
  {
    if ((m_phase != Phase::AwaitingLeg && m_phase != Phase::Failed) ||
        m_attempt == std::numeric_limits<uint64_t>::max())
      return std::nullopt;
    ++m_attempt;
    m_routeId = 0;
    auto const leg = m_legs[m_index];
    m_phase = leg.m_manual ? Phase::Manual : Phase::Preparing;
    return Request{CurrentToken(), leg};
  }

  bool Ready(Token token, RouterType mode, uint64_t routeId)
  {
    if (m_phase != Phase::Preparing || !Matches(token, mode) || routeId == 0)
      return false;
    m_routeId = routeId;
    m_phase = Phase::Ready;
    return true;
  }

  bool Start(Token token, RouterType mode, uint64_t routeId)
  {
    if (m_phase != Phase::Ready || !Matches(token, mode) || routeId != m_routeId)
      return false;
    m_phase = Phase::Following;
    return true;
  }

  bool ReplaceRoute(Token token, RouterType mode, uint64_t previousId, uint64_t nextId)
  {
    if (m_phase != Phase::Following || !Matches(token, mode) ||
        previousId != m_routeId || nextId <= previousId)
      return false;
    m_routeId = nextId;
    return true;
  }

  // Failure is not arrival. Retry starts the SAME leg with a fresh attempt.
  bool Fail(Token token, RouterType mode, uint64_t routeId = 0)
  {
    if ((m_phase != Phase::Preparing && m_phase != Phase::Ready && m_phase != Phase::Following) ||
        !Matches(token, mode) || routeId != m_routeId)
      return false;
    m_routeId = 0;
    m_phase = Phase::Failed;
    return true;
  }

  bool Arrive(Token token, RouterType mode, uint64_t routeId)
  {
    if (m_phase != Phase::Following || !Matches(token, mode) || routeId != m_routeId)
      return false;
    CompleteLeg();
    return true;
  }

  // Ruler/transit completion is explicit; it is not fabricated from road navigation callbacks.
  bool ConfirmManualArrival(Token token)
  {
    if (m_phase != Phase::Manual || !(token == CurrentToken()))
      return false;
    CompleteLeg();
    return true;
  }

  bool Advance(Token token)
  {
    if (m_phase != Phase::AwaitingTransition || !(token == CurrentToken()))
      return false;
    ++m_index;
    m_phase = Phase::AwaitingLeg;
    return true;
  }

  bool Cancel()
  {
    if (m_phase == Phase::Finished || m_phase == Phase::Cancelled)
      return false;
    m_routeId = 0;
    m_phase = Phase::Cancelled;
    return true;
  }

private:
  MixedFollowSequence(uint64_t session, std::vector<Leg> legs)
    : m_session(session), m_legs(std::move(legs))
  {}

  Token CurrentToken() const { return {m_session, m_attempt, m_index}; }
  bool Matches(Token token, RouterType mode) const
  {
    return token == CurrentToken() && mode == m_legs[m_index].m_mode;
  }
  void CompleteLeg()
  {
    m_routeId = 0;
    m_phase = m_index + 1 == m_legs.size() ? Phase::Finished : Phase::AwaitingTransition;
  }

  uint64_t m_session;
  std::vector<Leg> m_legs;
  size_t m_index = 0;
  uint64_t m_attempt = 0;
  uint64_t m_routeId = 0;
  Phase m_phase = Phase::AwaitingLeg;
};
}  // namespace routing
