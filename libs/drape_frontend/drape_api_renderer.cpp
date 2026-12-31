#include "drape_frontend/drape_api_renderer.hpp"
#include "drape_frontend/drape_api_builder.hpp"
#include "drape_frontend/frame_values.hpp"
#include "drape_frontend/shape_view_params.hpp"
#include "drape_frontend/visual_params.hpp"

#include "drape/glsl_types.hpp"
#include "drape/gpu_program.hpp"
#include "drape/render_bucket.hpp"
#include "drape/render_state.hpp"
#include "drape/overlay_tree.hpp"
#include "drape/texture_manager.hpp"
#include "drape/vertex_array_buffer.hpp"

#include "shaders/program_manager.hpp"
#include "shaders/program_params.hpp"
#include "shaders/programs.hpp"

#include "geometry/screenbase.hpp"

#include "base/matrix.hpp"

#include <algorithm>

namespace df
{
void DrapeApiRenderer::AddRenderProperties(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                                           std::vector<drape_ptr<DrapeApiRenderProperty>> && properties)
{
  if (properties.empty())
    return;

  size_t const startIndex = m_properties.size();
  m_properties.reserve(m_properties.size() + properties.size());
  std::move(properties.begin(), properties.end(), std::back_inserter(m_properties));
  for (size_t i = startIndex; i < m_properties.size(); i++)
  {
    for (auto const & bucket : m_properties[i]->m_buckets)
    {
      auto program = mng->GetProgram(bucket.first.GetProgram<gpu::Program>());
      program->Bind();
      bucket.second->GetBuffer()->Build(context, program);
    }
  }
}

void DrapeApiRenderer::RemoveRenderProperty(std::string const & id)
{
  m_properties.erase(
      std::remove_if(m_properties.begin(), m_properties.end(), [&id](auto const & p) { return p->m_id == id; }),
      m_properties.end());
}

void DrapeApiRenderer::Clear()
{
  m_properties.clear();
}

namespace
{
void RenderProperty(DrapeApiRenderProperty const & property,ref_ptr<dp::GraphicsContext> context,
    ref_ptr<gpu::ProgramManager> mng,ScreenBase const & screen,FrameValues const & frameValues)
{
  auto const & glyphParams = df::VisualParams::Instance().GetGlyphVisualParams();
    math::Matrix<float, 4, 4> const mv = screen.GetModelView(property.m_center, kShapeCoordScalar);
    for (auto const & bucket : property.m_buckets)
    {
      auto program = mng->GetProgram(bucket.first.GetProgram<gpu::Program>());
      program->Bind();
      dp::ApplyState(context, program, bucket.first);

      auto const p = bucket.first.GetProgram<gpu::Program>();
      if (p == gpu::Program::TextOutlinedGui || p == gpu::Program::TextStaticOutlinedGui)
      {
        gpu::GuiProgramParams params;
        frameValues.SetTo(params);
        params.m_modelView = glsl::make_mat4(mv.m_data);
        params.m_contrastGamma = glsl::vec2(glyphParams.m_guiContrast, glyphParams.m_guiGamma);
        if(property.m_contourLabelBounds)
        {
          params.m_isOutlinePass=1.0f;
          mng->GetParamsSetter()->Apply(context,program,params);
          bucket.second->Render(context,bucket.first.GetDrawAsLine());
        }
        params.m_isOutlinePass = 0.0f;
        mng->GetParamsSetter()->Apply(context, program, params);
      }
      else
      {
        gpu::MapProgramParams params;
        frameValues.SetTo(params);
        params.m_modelView = glsl::make_mat4(mv.m_data);
        mng->GetParamsSetter()->Apply(context, program, params);
      }

      bucket.second->Render(context, bucket.first.GetDrawAsLine());
    }
}
terrain::ContourScreenRect ScreenRect(m2::RectD const & r)
{
  return {r.minX(),r.minY(),r.maxX(),r.maxY()};
}
}  // namespace

void DrapeApiRenderer::Render(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                              ScreenBase const & screen, FrameValues const & frameValues)
{
  for(auto const & property:m_properties)
    if(!property->m_contourLabelBounds) RenderProperty(*property,context,mng,screen,frameValues);
}

void DrapeApiRenderer::RenderTerrainLabels(ref_ptr<dp::GraphicsContext> context,
    ref_ptr<gpu::ProgramManager> mng,ScreenBase const & screen,FrameValues const & values,
    ref_ptr<dp::TextureManager> textures,ref_ptr<dp::OverlayTree> mapLabels,
    ref_ptr<dp::OverlayTree> searchLabels)
{
  // Static GUI glyphs use screen-space bounds; no claim of correct
  // perspective label projection. Never compete with a pending tree.
  if(screen.isPerspective() || mapLabels->IsNeedUpdate() || searchLabels->IsNeedUpdate()) return;
  std::vector<terrain::ContourScreenRect> candidates,obstacles;
  std::vector<std::size_t> indices;
  double const pad=4.0*VisualParams::Instance().GetVisualScale();
  for(std::size_t i=0;i<m_properties.size();++i)
  {
    auto const & p=m_properties[i];
    if(!p->m_contourLabelBounds || !textures->AreGlyphsReady(p->m_contourLabelGlyphs)) continue;
    auto bounds=*p->m_contourLabelBounds;
    bounds.Offset(screen.GtoP(p->m_center));
    bounds.Inflate(pad,pad);
    candidates.push_back(ScreenRect(bounds));
    indices.push_back(i);
  }
  if(candidates.empty()) return;
  for(auto const & tree:{mapLabels,searchLabels})
    for(auto const & handle:tree->GetHandlesCache())
    {
      if(!handle->IsVisible()) continue;
      auto bounds=handle->GetPixelRect(screen,false);
      bounds.Inflate(pad,pad);
      obstacles.push_back(ScreenRect(bounds));
      if(obstacles.size()>terrain::kMaxContourLabelObstacles) return;
    }
  for(auto index:terrain::PlaceContourScreenLabels(ScreenRect(screen.PixelRect()),candidates,obstacles))
    RenderProperty(*m_properties[indices[index]],context,mng,screen,values);
}
}  // namespace df
