// SPDX-License-Identifier: GPL-3.0-or-later
#include "indexer/stored_altitude_decoder.hpp"

#include <cstdlib>
#include <iostream>
#include <stdexcept>

using feature::stored_altitude::Decode;
using Values = std::vector<int16_t>;

namespace
{
void Require(bool ok, char const * message)
{
  if (!ok) throw std::runtime_error(message);
}

// Encode independent bit fields according to generator Elias-delta format.
std::vector<uint8_t> Encode(Values const & values, int32_t minimum)
{
  std::vector<uint8_t> bytes;
  unsigned bit = 0;
  auto put = [&](uint32_t value, unsigned count)
  {
    for (unsigned i = 0; i < count; ++i, ++bit)
    {
      if (bit % 8 == 0) bytes.push_back(0);
      bytes.back() |= static_cast<uint8_t>(((value >> i) & 1U) << (bit % 8));
    }
  };
  auto width = [](uint32_t v)
  {
    unsigned n = 0;
    for (; v; v >>= 1) ++n;
    return n;
  };
  int32_t previous = minimum;
  for (auto v : values)
  {
    int32_t d = v - previous;
    uint32_t z = static_cast<uint32_t>(d < 0 ? -2 * d - 1 : 2 * d) + 1;
    unsigned n = width(z), gamma = width(n) - 1;
    put(0, gamma); put(1, 1); put(n, gamma); put(z, n - 1);
    previous = v;
  }
  return bytes;
}
}  // namespace

int main()
{
  try
  {
    Require(Decode({0x07}, 3, 0, false) == Values({0,0,0}), "actual zeros");
    Values const values{-32767,32767,0,-10,32767,-32767};
    auto const encoded = Encode(values, -32767);
    Require(Decode(encoded, values.size(), -32767, false) == values, "signed extremes and changes");
    auto padded = encoded;
    padded.resize(padded.size()+7, 0);
    Require(Decode(padded, values.size(), -32767, true) == values, "last record alignment");
    Require(Decode(padded, values.size(), -32767, false).empty(), "nonfinal extra data");
    padded.back() = 1;
    Require(Decode(padded, values.size(), -32767, true).empty(), "nonzero trailing data");
    auto shortRecord = encoded; shortRecord.pop_back();
    Require(Decode(shortRecord, values.size(), -32767, false).empty(), "truncation");
    Require(Decode({0,0,0}, 1, 0, false).empty(), "overlong Elias prefix");
    Require(Decode(Encode({-1},0),1,0,false).empty(), "below section minimum");
    Require(Decode({1},1,-32768,false).empty(), "invalid minimum");
    Require(Decode({1},0,0,false).empty(), "zero count");
    Require(Decode({1},200001,0,false).empty(), "point cap");
    Require(Decode({0x81},1,0,false).empty(), "nonzero bit padding");
    // All signed sample values in one record and deterministic random walks.
    Values ramp;
    for (int i = -32767; i <= 32767; ++i) ramp.push_back(static_cast<int16_t>(i));
    Require(Decode(Encode(ramp,-32767),ramp.size(),-32767,false)==ramp,"full signed range");
    uint32_t rng=0x9e3779b9U;
    for (int run=0;run<100;++run)
    {
      Values samples;
      for(int i=0;i<256;++i)
      {
        rng=rng*1664525U+1013904223U;
        samples.push_back(static_cast<int16_t>(static_cast<int32_t>(rng%65535U)-32767));
      }
      Require(Decode(Encode(samples,-32767),samples.size(),-32767,false)==samples,"random round trip");
    }
    std::cout << "MWM stored altitude decoder: 13 checks and 100 round trips passed\n";
    return EXIT_SUCCESS;
  }
  catch(std::exception const & e)
  {
    std::cerr << e.what() << '\n';
    return EXIT_FAILURE;
  }
}
