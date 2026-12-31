// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <filesystem>
#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <cerrno>
#include <fcntl.h>
#include <sys/file.h>
#include <unistd.h>
#endif

namespace exploresense::platform::detail
{
namespace fs=std::filesystem;
// Internal cooperative lock. Do not remove its file while owners may exist.
struct LocalFileLock
{
  LocalFileLock(LocalFileLock const &)=delete;
  LocalFileLock & operator=(LocalFileLock const &)=delete;
#ifdef _WIN32
  HANDLE handle=INVALID_HANDLE_VALUE;
  explicit LocalFileLock(fs::path const & path)
    : handle(CreateFileW(path.c_str(),GENERIC_READ|GENERIC_WRITE,0,nullptr,OPEN_ALWAYS,
                         FILE_ATTRIBUTE_NORMAL,nullptr)) {}
  bool Held() const { return handle!=INVALID_HANDLE_VALUE; }
  ~LocalFileLock() { if(Held()) CloseHandle(handle); }
#else
  int fd=-1;
  explicit LocalFileLock(fs::path const & path)
  {
    fd=open(path.c_str(),O_RDWR|O_CREAT|O_CLOEXEC|O_NOFOLLOW,0600);
    if(fd>=0 && flock(fd,LOCK_EX|LOCK_NB)!=0) { close(fd); fd=-1; }
  }
  bool Held() const { return fd>=0; }
  ~LocalFileLock() { if(Held()) close(fd); }
#endif
};
}  // namespace exploresense::platform::detail
