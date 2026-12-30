// SPDX-License-Identifier: GPL-3.0-or-later
#include "drape_frontend/terrain_raster_renderer.hpp"

#include "drape_frontend/frame_values.hpp"
#include "drape_frontend/render_state_extension.hpp"
#include "drape_frontend/shape_view_params.hpp"

#include "drape/glsl_types.hpp"
#include "drape/mesh_object.hpp"
#include "drape/texture.hpp"
#include "geometry/screenbase.hpp"
#include "shaders/program_manager.hpp"
#include "shaders/program_params.hpp"

#include <algorithm>
#include <utility>

namespace df
{
namespace
{
class TerrainTexture final : public dp::Texture
{
public:
  ref_ptr<ResourceInfo> FindResource(Key const &,bool & newResource) override
  {
    newResource=false;
    return nullptr;
  }
};
}  // namespace

struct TerrainRasterRenderer::GpuTile
{
  // Mesh and temporary render state cannot outlive their texture.
  drape_ptr<TerrainTexture> texture;
  drape_ptr<dp::MeshObject> mesh;
  m2::PointD center;
  std::shared_ptr<terrain::MapTileImage const> source;

  GpuTile(ref_ptr<dp::GraphicsContext> context,terrain::MapTileFrameEntry const & entry,int side)
    : texture(make_unique_dp<TerrainTexture>()),
      mesh(make_unique_dp<dp::MeshObject>(context,dp::MeshObject::DrawPrimitive::TriangleStrip,"Terrain raster")),
      source(entry.image)
  {
    auto bytes=terrain::MapTileRgba(*source,side);
    dp::Texture::Params params;
    params.m_width=static_cast<uint32_t>(side);
    params.m_height=static_cast<uint32_t>(side);
    params.m_format=dp::TextureFormat::RGBA8;
    // Do not blend transparent missing texels into a valid color.
    params.m_filter=dp::TextureFilter::Nearest;
    params.m_allocator=dp::GetDefaultAllocator(context);
    texture->Create(context,params,make_ref(bytes.data()));

    auto const bounds=terrain::ProjectedTileBounds(entry.key);
    center=m2::PointD((bounds.west+bounds.east)*0.5,(bounds.south+bounds.north)*0.5);
    float const half=static_cast<float>((bounds.east-bounds.west)*0.5*kShapeCoordScalar);
    // NW, SW, NE, SE, north at texture row zero. World-relative local
    // positions use the existing Texturing vertex format, zero pixel offset.
    std::vector<float> vertices{
        -half, half,0,0, 0,0, 0,0,
        -half,-half,0,0, 0,0, 0,1,
         half, half,0,0, 0,0, 1,0,
         half,-half,0,0, 0,0, 1,1};
    mesh->SetBuffer(0,std::move(vertices),8*sizeof(float));
    mesh->SetAttribute("a_position",0,0,4);
    mesh->SetAttribute("a_normal",0,4*sizeof(float),2);
    mesh->SetAttribute("a_colorTexCoords",0,6*sizeof(float),2);
  }
};

TerrainRasterRenderer::TerrainRasterRenderer()=default;
TerrainRasterRenderer::~TerrainRasterRenderer()=default;

bool TerrainRasterRenderer::SetFrame(terrain::MapTileFrame frame)
{
  frame.Validate();
  if(m_frame && frame.revision<=m_frame->revision) return false;
  if(!m_frame || frame.generation!=m_frame->generation || frame.side!=m_frame->side)
    m_tiles.clear();
  else
  {
    std::erase_if(m_tiles,[&](auto const & item) {
      return std::none_of(frame.entries.begin(),frame.entries.end(),[&](auto const & entry) {
        return entry.key==item.first && entry.image==item.second->source;
      });
    });
  }
  m_frame=std::move(frame);
  return true;
}

void TerrainRasterRenderer::ClearContextDependentResources()
{
  // Retain CPU snapshot for context restoration, not stale GPU handles.
  m_tiles.clear();
}

void TerrainRasterRenderer::Render(ref_ptr<dp::GraphicsContext> context,
    ref_ptr<gpu::ProgramManager> manager,ScreenBase const & screen,int engineZoom,
    FrameValues const & values)
{
  if(!m_frame || m_frame->entries.empty() || m_frame->opacity==0 ||
      m_frame->entries.front().key.zoom+1!=engineZoom)
    return;

  // CPU snapshot is bounded; only visible tiles at exactly this zoom may
  // be submitted. New textures are created on the active render context.
  // Caller coalesces frames; upload profiling is still required.
  for(auto const & entry:m_frame->entries)
  {
    auto const bounds=terrain::ProjectedTileBounds(entry.key);
    m2::RectD const rect(bounds.west,bounds.south,bounds.east,bounds.north);
    if(!screen.ClipRect().IsIntersect(rect)) continue;
    auto it=m_tiles.find(entry.key);
    if(it==m_tiles.end())
      it=m_tiles.emplace(entry.key,make_unique_dp<GpuTile>(context,entry,m_frame->side)).first;
    auto & tile=*it->second;
    auto state=CreateRenderState(gpu::Program::Texturing,DepthLayer::GeometryLayer);
    state.SetDepthTestEnabled(false);
    state.SetBlending(dp::Blending(true));
    state.SetTextureFilter(dp::TextureFilter::Nearest);
    state.SetColorTexture(make_ref(tile.texture));
    gpu::MapProgramParams params;
    values.SetTo(params);
    params.m_modelView=glsl::make_mat4(screen.GetModelView(tile.center,kShapeCoordScalar).m_data);
    params.m_opacity=m_frame->opacity;
    tile.mesh->Render(context,manager->GetProgram(gpu::Program::Texturing),
        state,manager->GetParamsSetter(),params);
  }
}
}  // namespace df
