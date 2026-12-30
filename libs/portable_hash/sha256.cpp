// SPDX-License-Identifier: GPL-3.0-or-later
#include "portable_hash/sha256.hpp"

#include <algorithm>
#include <bit>
#include <limits>
#include <stdexcept>

namespace portable_hash
{
namespace
{
constexpr std::array<std::uint32_t, 64> kRound = {
  0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
  0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
  0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
  0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
  0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
  0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
  0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
  0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2};

using State = std::array<std::uint32_t, 8>;

void Transform(State & state, std::span<std::uint8_t const, 64> block)
{
  std::array<std::uint32_t, 64> w{};
  for (std::size_t i = 0; i < 16; ++i)
    for (std::size_t j = 0; j < 4; ++j)
      w[i] = (w[i] << 8) | block[4 * i + j];
  for (std::size_t i = 16; i < w.size(); ++i)
  {
    auto const a = w[i - 15], b = w[i - 2];
    auto const s0 = std::rotr(a, 7) ^ std::rotr(a, 18) ^ (a >> 3);
    auto const s1 = std::rotr(b, 17) ^ std::rotr(b, 19) ^ (b >> 10);
    w[i] = w[i - 16] + s0 + w[i - 7] + s1;
  }
  auto [a,b,c,d,e,f,g,h] = state;
  for (std::size_t i = 0; i < w.size(); ++i)
  {
    auto const s1 = std::rotr(e, 6) ^ std::rotr(e, 11) ^ std::rotr(e, 25);
    auto const ch = (e & f) ^ (~e & g);
    auto const t1 = h + s1 + ch + kRound[i] + w[i];
    auto const s0 = std::rotr(a, 2) ^ std::rotr(a, 13) ^ std::rotr(a, 22);
    auto const maj = (a & b) ^ (a & c) ^ (b & c);
    h = g; g = f; f = e; e = d + t1;
    d = c; c = b; b = a; a = t1 + s0 + maj;
  }
  State const result{a,b,c,d,e,f,g,h};
  for (std::size_t i = 0; i < state.size(); ++i)
    state[i] += result[i];
}
}  // namespace

void Sha256Stream::Update(std::span<std::uint8_t const> bytes)
{
  if(bytes.size()>std::numeric_limits<std::uint64_t>::max()/8-m_size)
    throw std::invalid_argument("SHA-256 input too large");
  auto const buffered=static_cast<std::size_t>(m_size%64);
  m_size+=static_cast<std::uint64_t>(bytes.size());
  if(buffered!=0)
  {
    auto const take=std::min(bytes.size(),64-buffered);
    std::copy_n(bytes.begin(),take,m_tail.begin()+static_cast<std::ptrdiff_t>(buffered));
    bytes=bytes.subspan(take);
    if(buffered+take<64) return;
    Transform(m_state,m_tail);
  }
  while(bytes.size()>=64)
  {
    Transform(m_state,bytes.first<64>());
    bytes=bytes.subspan(64);
  }
  std::copy(bytes.begin(),bytes.end(),m_tail.begin());
}
Sha256Digest Sha256Stream::Digest() const
{
  auto state=m_state;
  auto const bitLength=m_size*8;
  auto const buffered=static_cast<std::size_t>(m_size%64);
  std::array<std::uint8_t,128> tail{};
  std::copy_n(m_tail.begin(),buffered,tail.begin());
  tail[buffered]=0x80;
  std::size_t const size=buffered<56 ? 64 : 128;
  for(std::size_t i=0;i<8;++i)
    tail[size-1-i]=static_cast<std::uint8_t>(bitLength>>(i*8));
  Transform(state,std::span<std::uint8_t const,64>(tail.data(),64));
  if(size==128) Transform(state,std::span<std::uint8_t const,64>(tail.data()+64,64));
  Sha256Digest digest{};
  for(std::size_t i=0;i<state.size();++i)
    for(std::size_t j=0;j<4;++j)
      digest[4*i+j]=static_cast<std::uint8_t>(state[i]>>(24-8*j));
  return digest;
}
Sha256Digest Sha256(std::span<std::uint8_t const> bytes)
{
  Sha256Stream stream;
  stream.Update(bytes);
  return stream.Digest();
}
}  // namespace portable_hash
