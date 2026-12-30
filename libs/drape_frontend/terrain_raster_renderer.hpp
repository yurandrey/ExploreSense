// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "drape/pointers.hpp"
#include "terrain/terrain_map_tiles.hpp"

#include <map>
#include <optional>

class ScreenBase;
namespace dp
{
class GraphicsContext;
class MeshObject;
class Texture;
}
namespace gpu { class ProgramManager; }

namespace df
{
struct FrameValues;

// Render-thread-only. CPU worker supplies complete validated frames.
// No file access, terrain computations, network or graphics API-specific
// code here. GPU resources are cleared while the context is still current.
class TerrainRasterRenderer
{
public:
  TerrainRasterRenderer();
  ~TerrainRasterRenderer();
  bool SetFrame(terrain::MapTileFrame frame);
  void ClearContextDependentResources();
  void Render(ref_ptr<dp::GraphicsContext> context,ref_ptr<gpu::ProgramManager> manager,
              ScreenBase const & screen,int engineZoom,FrameValues const & values);

private:
  struct GpuTile;
  std::optional<terrain::MapTileFrame> m_frame;
  std::map<terrain::MapTileKey,drape_ptr<GpuTile>> m_tiles;
};
}  // namespace df
