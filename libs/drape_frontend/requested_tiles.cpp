#include "drape_frontend/requested_tiles.hpp"

namespace df
{
void RequestedTiles::Set(ScreenBase const & screen, bool have3dBuildings, bool forceRequest, bool forceUserMarksRequest,
                         TTilesCollection && tiles)
{
  std::lock_guard<std::mutex> lock(m_mutex);
  m_tiles = std::move(tiles);
  m_screen = screen;
  m_have3dBuildings = have3dBuildings;
  m_forceRequest = forceRequest;
  m_forceUserMarksRequest = forceUserMarksRequest;
}

TTilesCollection RequestedTiles::GetTiles()
{
  TTilesCollection tiles;
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_tiles.swap(tiles);
  }
  return tiles;
}

void RequestedTiles::GetParams(ScreenBase & screen, bool & have3dBuildings, bool & forceRequest,
                               bool & forceUserMarksRequest)
{
  std::lock_guard<std::mutex> lock(m_mutex);
  screen = m_screen;
  have3dBuildings = m_have3dBuildings;
  forceRequest = m_forceRequest;
  forceUserMarksRequest = m_forceUserMarksRequest;
}

bool RequestedTiles::CheckTileKey(TileKey const & tileKey) const
{
  std::lock_guard<std::mutex> lock(m_mutex);
  if (m_tiles.empty())
    return true;

  return m_tiles.find(tileKey) != m_tiles.end();
}
void RequestedTiles::UpdateTerrainViewport(ScreenBase const & screen,int engineZoom)
{
  // Initially qualify detailed terrain only. Low-zoom overview requires
  // a separate downsampling strategy; do not generate huge sparse tiles.
  terrain::MapViewportSelection selection;
  if(engineZoom>=11 && engineZoom<=23)
  {
    auto const rect=screen.ClipRect();
    selection=terrain::SelectMapViewport(
        {rect.minX(),rect.minY(),rect.maxX(),rect.maxY()},engineZoom-1);
  }
  std::lock_guard lock(m_mutex);
  m_terrainViewport.Update(std::move(selection));
}
terrain::MapViewportSnapshot RequestedTiles::GetTerrainViewport() const
{
  std::lock_guard lock(m_mutex);
  return m_terrainViewport.Get();
}
}  // namespace df
