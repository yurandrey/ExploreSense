#include "storage/workspace_map_provenance.hpp"

#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>

namespace fs = std::filesystem;
namespace p = storage::workspace_provenance;

namespace
{
int checks = 0;
void Check(bool value, char const * message)
{
  if (!value)
    throw std::runtime_error(message);
  ++checks;
}
void Write(fs::path const & file, std::string const & bytes)
{
  std::ofstream out(file, std::ios::binary | std::ios::trunc);
  out << bytes;
  out.close();
  if (!out)
    throw std::runtime_error("test file write");
}
struct Temp
{
  fs::path path;
  Temp()
  {
    std::string pattern = (fs::temp_directory_path() / "es-provenance-XXXXXX").string();
    auto * result = ::mkdtemp(pattern.data());
    if (!result)
      throw std::runtime_error("mkdtemp");
    path = result;
  }
  ~Temp()
  {
    std::error_code ec;
    fs::remove_all(path, ec);
  }
};
}  // namespace

int main()
{
  try
  {
    Temp tmp;
    auto const map = tmp.path / "map.mwm";
    auto const directory = tmp.path / "owners";
    auto const record = directory / p::RecordName("region");
    std::string const uuid = "00000000-0000-0000-0000-000000000001";
    auto const token = uuid + "/" + uuid + "/" + uuid + "/" + std::string(64, 'a');
    Check(p::ValidToken(token), "valid token");
    Check(!p::ValidToken(token + "x"), "length");
    Check(!p::ValidToken(std::string(175, 'a')), "token structure");
    Check(p::RecordName("../region") == "2e2e2f726567696f6e.owner", "escaped record name");
    Check(p::RecordName(std::string(101, 'a')).empty(), "record name limit");
    Check(p::Forget(directory, "region"), "missing directory");
    Check(!p::Save(directory, "region", map, 123, token), "missing file");
    Write(map, "map1");
    Check(p::Save(directory, "region", map, 123, token), "save");
    Check(p::Read(directory, "region", map, 123) == token, "reopen exact record");
    Check(p::Read(directory, "region", map, 124).empty(), "wrong version");
    Check(p::Read(directory, "other", map, 123).empty(), "wrong region");
    auto const oldTime = fs::last_write_time(map);
    auto const replacement = tmp.path / "replacement";
    Write(replacement, "map2");
    fs::last_write_time(replacement, oldTime);
    fs::rename(replacement, map);
    Check(p::Read(directory, "region", map, 123).empty(), "same size and time replacement");
    Check(p::Save(directory, "region", map, 123, token), "resave replacement");
    Write(map, "changed");
    Check(p::Read(directory, "region", map, 123).empty(), "changed map");
    Check(p::Save(directory, "region", map, 123, token), "resave modified map");
    Write(record, "partial");
    Check(p::Read(directory, "region", map, 123).empty(), "partial record");
    Check(p::Save(directory, "region", map, 123, token), "replace partial record");
    Check(p::Forget(directory, "region"), "durable revoke");
    Check(p::Read(directory, "region", map, 123).empty(), "revoked record");
    Check(p::Forget(directory, "region"), "idempotent revoke");
    auto const link = tmp.path / "link.mwm";
    fs::create_symlink(map, link);
    Check(!p::Save(directory, "region", link, 123, token), "reject symlink");
    fs::remove(link);
    fs::create_hard_link(map, link);
    Check(!p::Save(directory, "region", map, 123, token), "reject shared inode");
    fs::remove(link);
    fs::create_symlink(map, record);
    Check(p::Read(directory, "region", map, 123).empty(), "reject symlink record");
    Check(p::Save(directory, "region", map, 123, token), "atomic replacement of symlink");
    Check(p::Read(directory, "region", map, 123) == token, "reopened after replacement");
    Check(fs::file_size(map) == 7, "map not modified by record operations");
    std::cout << checks << " provenance checks passed\n";
    return 0;
  }
  catch (std::exception const & ex)
  {
    std::cerr << "provenance test failed after " << checks << " checks: " << ex.what() << '\n';
    return 1;
  }
}
