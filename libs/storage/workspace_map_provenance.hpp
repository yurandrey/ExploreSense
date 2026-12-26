#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>

#if defined(__linux__)
#include <cerrno>
#include <cstdio>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

namespace storage::workspace_provenance
{
// Local evidence only. A matching record is not by itself permission to delete.
// Never trust names, map versions or wall-clock ordering as installation identity.
inline bool ValidToken(std::string_view token)
{
  if (token.size() != 175)
    return false;
  for (size_t i = 0; i < token.size(); ++i)
  {
    char const c = token[i];
    if (i == 36 || i == 73 || i == 110)
    {
      if (c != '/')
        return false;
    }
    else if (i < 110 && (i % 37 == 8 || i % 37 == 13 || i % 37 == 18 || i % 37 == 23))
    {
      if (c != '-')
        return false;
    }
    else if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')))
      return false;
  }
  return true;
}

inline std::string RecordName(std::string_view region)
{
  if (region.empty() || region.size() > 100)
    return {};
  std::string name;
  for (unsigned char c : region)
  {
    name += "0123456789abcdef"[c >> 4];
    name += "0123456789abcdef"[c & 15];
  }
  return name + ".owner";
}

#if defined(__linux__)
class Fd
{
public:
  explicit Fd(int value) : m_value(value) {}
  ~Fd()
  {
    if (m_value >= 0)
      ::close(m_value);
  }
  Fd(Fd const &) = delete;
  Fd & operator=(Fd const &) = delete;
  int Get() const { return m_value; }
  explicit operator bool() const { return m_value >= 0; }

private:
  int m_value;
};

inline std::string Fingerprint(std::string const & path, int64_t version)
{
  Fd fd(::open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK));
  struct stat st {};
  if (!fd || ::fstat(fd.Get(), &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0 ||
      st.st_ino == 0 || st.st_nlink != 1)
    return {};
  return std::to_string(version) + " " + std::to_string(st.st_dev) + " " +
         std::to_string(st.st_ino) + " " + std::to_string(st.st_size) + " " +
         std::to_string(st.st_mtim.tv_sec) + " " + std::to_string(st.st_mtim.tv_nsec) + " " +
         std::to_string(st.st_ctim.tv_sec) + " " + std::to_string(st.st_ctim.tv_nsec);
}

inline bool RemoveAt(int dir, std::string const & name)
{
  return ::unlinkat(dir, name.c_str(), 0) == 0 || errno == ENOENT;
}

inline bool Forget(std::string const & directory, std::string_view region)
{
  auto const name = RecordName(region);
  if (name.empty() || directory.empty())
    return false;
  Fd dir(::open(directory.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW));
  if (!dir)
    return errno == ENOENT;
  bool changed = false;
  auto const erase = [&](std::string const & item)
  {
    if (::unlinkat(dir.Get(), item.c_str(), 0) == 0)
    {
      changed = true;
      return true;
    }
    return errno == ENOENT;
  };
  bool const removed = erase(name);
  bool const temporary = erase(name + ".tmp");
  return removed && temporary && (!changed || ::fsync(dir.Get()) == 0);
}

inline std::string Read(std::string const & directory, std::string_view region,
                        std::string const & path, int64_t version)
{
  auto const name = RecordName(region);
  auto const identity = Fingerprint(path, version);
  if (name.empty() || identity.empty() || directory.empty())
    return {};
  Fd dir(::open(directory.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW));
  if (!dir)
    return {};
  Fd file(::openat(dir.Get(), name.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK));
  struct stat st {};
  if (!file || ::fstat(file.Get(), &st) != 0 || !S_ISREG(st.st_mode) ||
      st.st_nlink != 1 || st.st_size <= 0 || st.st_size > 512)
    return {};
  std::string record;
  char buffer[256];
  for (;;)
  {
    auto const size = ::read(file.Get(), buffer, sizeof(buffer));
    if (size < 0 && errno == EINTR)
      continue;
    if (size < 0 || (size > 0 && record.size() + static_cast<size_t>(size) > 512))
      return {};
    if (size == 0)
      break;
    record.append(buffer, static_cast<size_t>(size));
  }
  if (record.size() != 5 + 175 + 1 + identity.size() + 1 || record.compare(0, 5, "ESM1\n") != 0 ||
      record.compare(180, std::string::npos, "\n" + identity + "\n") != 0)
    return {};
  auto const token = record.substr(5, 175);
  if (!ValidToken(token) || Fingerprint(path, version) != identity)
    return {};
  return token;
}

inline bool Save(std::string const & directory, std::string_view region, std::string const & path,
                 int64_t version, std::string const & token)
{
  auto const name = RecordName(region);
  auto const identity = Fingerprint(path, version);
  if (name.empty() || identity.empty() || directory.empty() || !ValidToken(token))
    return false;
  if (::mkdir(directory.c_str(), 0700) != 0 && errno != EEXIST)
    return false;
  Fd dir(::open(directory.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW));
  if (!dir)
    return false;
  auto const temporary = name + ".tmp";
  if (!RemoveAt(dir.Get(), temporary))
    return false;
  Fd file(::openat(dir.Get(), temporary.c_str(),
                   O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0600));
  if (!file)
    return false;
  auto const record = "ESM1\n" + token + "\n" + identity + "\n";
  size_t offset = 0;
  while (offset < record.size())
  {
    auto const size = ::write(file.Get(), record.data() + offset, record.size() - offset);
    if (size < 0 && errno == EINTR)
      continue;
    if (size <= 0)
      break;
    offset += static_cast<size_t>(size);
  }
  if (offset == record.size() && ::fsync(file.Get()) == 0 && Fingerprint(path, version) == identity &&
      ::renameat(dir.Get(), temporary.c_str(), dir.Get(), name.c_str()) == 0 &&
      ::fsync(dir.Get()) == 0 && Read(directory, region, path, version) == token)
    return true;
  RemoveAt(dir.Get(), temporary);
  RemoveAt(dir.Get(), name);
  ::fsync(dir.Get());
  return false;
}
#else
inline bool Forget(std::string const &, std::string_view) { return true; }
inline std::string Read(std::string const &, std::string_view, std::string const &, int64_t) { return {}; }
inline bool Save(std::string const &, std::string_view, std::string const &, int64_t, std::string const &)
{
  return false;
}
#endif
}  // namespace storage::workspace_provenance
