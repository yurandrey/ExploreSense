#pragma once

#include "drape_frontend/drape_api.hpp"
#include "terrain/terrain_map_contours.hpp"

#include "drape/pointers.hpp"
#include "drape/render_bucket.hpp"
#include "drape/render_state.hpp"
#include "drape/texture_manager.hpp"

#include "geometry/point2d.hpp"

#include <string>
#include <utility>
#include <vector>

namespace dp
{
class GraphicsContext;
}  // namespace dp

namespace df
{
struct DrapeApiRenderProperty
{
  std::string m_id;
  m2::PointD m_center;
  std::vector<std::pair<dp::RenderState, drape_ptr<dp::RenderBucket>>> m_buckets;
};

class DrapeApiBuilder
{
public:
  void BuildTerrainContours(ref_ptr<dp::GraphicsContext> context,terrain::MapContourFrame const & frame,
      bool dark,ref_ptr<dp::TextureManager> textures,
      std::vector<drape_ptr<DrapeApiRenderProperty>> & properties);
  void BuildLines(ref_ptr<dp::GraphicsContext> context, DrapeApi::TLines & lines, ref_ptr<dp::TextureManager> textures,
                  std::vector<drape_ptr<DrapeApiRenderProperty>> & properties);
};
}  // namespace df
