// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <array>
#include <filesystem>
#include <stdexcept>
#include <utility>

namespace exploresense::platform
{
enum class WorkspaceSection
{
  Bookmarks, Routes, Tracks, Notes, Settings, ResourceRequests, Revisions,
  Maps, Dem, Imagery, World
};

// Explicit local initialization only. Trusted parent is selected and
// exclusively managed by the caller. Not a SAF adapter or migration.
// No concurrent external path mutation is supported.
class WorkspaceLayout
{
public:
  static constexpr auto Sections()
  {
    return std::array{WorkspaceSection::Bookmarks,WorkspaceSection::Routes,
        WorkspaceSection::Tracks,WorkspaceSection::Notes,WorkspaceSection::Settings,
        WorkspaceSection::ResourceRequests,WorkspaceSection::Revisions,
        WorkspaceSection::Maps,WorkspaceSection::Dem,WorkspaceSection::Imagery,
        WorkspaceSection::World};
  }
  static WorkspaceLayout Initialize(std::filesystem::path const & parent)
  {
    namespace fs=std::filesystem;
    if(!parent.is_absolute() || !fs::is_directory(parent) || fs::canonical(parent)!=parent)
      throw std::invalid_argument("Workspace requires canonical trusted parent");
    WorkspaceLayout result(parent/"ExploreSense");
    EnsureDirectory(result.Root());
    EnsureDirectory(result.SyncRoot());
    EnsureDirectory(result.LocalRoot());
    for(auto section:Sections()) EnsureDirectory(result.Directory(section));
    return result;
  }
  std::filesystem::path const & Root() const { return m_root; }
  std::filesystem::path SyncRoot() const { return m_root/"sync"; }
  std::filesystem::path LocalRoot() const { return m_root/"local"; }
  std::filesystem::path Directory(WorkspaceSection section) const
  {
    switch(section)
    {
    case WorkspaceSection::Bookmarks: return SyncRoot()/"bookmarks";
    case WorkspaceSection::Routes: return SyncRoot()/"routes";
    case WorkspaceSection::Tracks: return SyncRoot()/"tracks";
    case WorkspaceSection::Notes: return SyncRoot()/"notes";
    case WorkspaceSection::Settings: return SyncRoot()/"settings";
    case WorkspaceSection::ResourceRequests: return SyncRoot()/"resources";
    case WorkspaceSection::Revisions: return SyncRoot()/"revisions";
    case WorkspaceSection::Maps: return LocalRoot()/"maps";
    case WorkspaceSection::Dem: return LocalRoot()/"dem";
    case WorkspaceSection::Imagery: return LocalRoot()/"imagery";
    case WorkspaceSection::World: return LocalRoot()/"world";
    }
    throw std::invalid_argument("Unknown workspace section");
  }
private:
  explicit WorkspaceLayout(std::filesystem::path root):m_root(std::move(root)) {}
  static void EnsureDirectory(std::filesystem::path const & path)
  {
    namespace fs=std::filesystem;
    auto const status=fs::symlink_status(path);
    if(status.type()==fs::file_type::not_found)
      fs::create_directory(path);
    if(!fs::is_directory(fs::symlink_status(path)) || fs::canonical(path)!=path)
      throw std::runtime_error("Workspace directory is missing or aliased");
  }
  std::filesystem::path m_root;
};
}  // namespace exploresense::platform
