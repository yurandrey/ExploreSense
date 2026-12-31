#include "drape_frontend/drape_api_builder.hpp"
#include "drape_frontend/batcher_bucket.hpp"
#include "drape_frontend/colored_symbol_shape.hpp"
#include "drape_frontend/gui/gui_text.hpp"
#include "drape_frontend/line_shape.hpp"
#include "drape_frontend/map_shape.hpp"
#include "drape_frontend/shape_view_params.hpp"
#include "drape_frontend/tile_key.hpp"

#include "drape/attribute_provider.hpp"
#include "drape/batcher.hpp"
#include "drape/drape_global.hpp"
#include "drape/glsl_types.hpp"

#include "indexer/feature_decl.hpp"

#include "geometry/rect2d.hpp"
#include "geometry/spline.hpp"

#include "coding/point_coding.hpp"

#include "base/stl_helpers.hpp"
#include "base/string_utils.hpp"
#include <algorithm>

namespace
{
void BuildText(ref_ptr<dp::GraphicsContext> context, std::string const & str, dp::FontDecl const & font,
               m2::PointD const & position, m2::PointD const & center, ref_ptr<dp::TextureManager> textures,
               dp::Batcher & batcher)
{
  gui::StaticLabel::LabelResult result;
  gui::StaticLabel::CacheStaticText(str, "\n", dp::LeftTop, font, textures, result);
  glsl::vec2 const pt = glsl::ToVec2(df::MapShape::ConvertToLocal(position, center, df::kShapeCoordScalar));
  for (gui::StaticLabel::Vertex & v : result.m_buffer)
    v.m_position = glsl::vec3(pt, 0.0f);

  dp::AttributeProvider provider(1 /* streamCount */, static_cast<uint32_t>(result.m_buffer.size()));
  provider.InitStream(0 /* streamIndex */, gui::StaticLabel::Vertex::GetBindingInfo(),
                      make_ref(result.m_buffer.data()));

  batcher.InsertListOfStrip(context, result.m_state, make_ref(&provider), dp::Batcher::VertexPerQuad);
}
}  // namespace

namespace df
{
void DrapeApiBuilder::BuildLines(ref_ptr<dp::GraphicsContext> context, DrapeApi::TLines & lines,
                                 ref_ptr<dp::TextureManager> textures,
                                 std::vector<drape_ptr<DrapeApiRenderProperty>> & properties)
{
  properties.reserve(lines.size());

  uint32_t constexpr kMaxSize = 5000;
  uint32_t constexpr kFontSize = 14;
  FeatureID fakeFeature;

  for (auto & line : lines)
  {
    std::string const & id = line.first;

    DrapeApiLineData & data = line.second;
    base::Unique(data.m_points,
                 [](m2::PointD const & p1, m2::PointD const & p2) { return p1.EqualDxDy(p2, kMwmPointAccuracy); });

    m2::RectD rect;
    for (auto const & p : data.m_points)
      rect.Add(p);

    dp::Batcher batcher(kMaxSize, kMaxSize);
    batcher.SetBatcherHash(static_cast<uint64_t>(BatcherBucket::Default));
    auto property = make_unique_dp<DrapeApiRenderProperty>();
    property->m_center = rect.Center();
    {
      dp::SessionGuard guard(context, batcher,
                             [&property, &id](dp::RenderState const & state, drape_ptr<dp::RenderBucket> && b)
      {
        property->m_id = id;
        property->m_buckets.emplace_back(state, std::move(b));
      });

      if (data.m_points.size() > 1)
      {
        m2::SharedSpline spline(data.m_points);
        LineViewParams lvp;
        lvp.m_tileCenter = property->m_center;
        lvp.m_depthTestEnabled = false;
        lvp.m_minVisibleScale = 1;
        lvp.m_cap = dp::RoundCap;
        lvp.m_color = data.m_color;
        lvp.m_width = data.m_width;
        lvp.m_join = dp::RoundJoin;
        LineShape(spline, lvp).Draw(context, make_ref(&batcher), textures);
      }

      if (data.m_showPoints)
      {
        ColoredSymbolViewParams cvp;
        cvp.m_tileCenter = property->m_center;
        cvp.m_depthTestEnabled = false;
        cvp.m_minVisibleScale = 1;
        cvp.m_shape = ColoredSymbolViewParams::Shape::Circle;
        cvp.m_color = data.m_color;
        cvp.m_radiusInPixels = data.m_width * 2.0f;
        for (m2::PointD const & pt : data.m_points)
        {
          ColoredSymbolShape(m2::PointD(pt), cvp, TileKey(), 0 /* textIndex */, false /* need overlay */)
              .Draw(context, make_ref(&batcher), textures);
        }
      }

      if (data.m_markPoints || data.m_showId)
      {
        dp::FontDecl font(data.m_color, kFontSize);
        size_t index = 0;
        for (m2::PointD const & pt : data.m_points)
        {
          if (index > 0 && !data.m_markPoints)
            break;

          std::string s;
          if (data.m_markPoints)
            s = strings::to_string(index) + ((data.m_showId && index == 0) ? (" (" + id + ")") : "");
          else
            s = id;

          BuildText(context, s, font, pt, property->m_center, textures, batcher);
          index++;
        }
      }
    }

    if (!property->m_buckets.empty())
      properties.push_back(std::move(property));
  }
}
void DrapeApiBuilder::BuildTerrainContours(ref_ptr<dp::GraphicsContext> context,
    terrain::MapContourFrame const & frame,bool dark,ref_ptr<dp::TextureManager> textures,
    std::vector<drape_ptr<DrapeApiRenderProperty>> & properties)
{
  auto const batches=terrain::BatchMapContourStrokes(frame);
  properties.reserve(batches.size());
  for(auto const & batch:batches)
  {
    auto property=make_unique_dp<DrapeApiRenderProperty>();
    auto const rect=terrain::ProjectedTileBounds(batch.key);
    property->m_center=m2::PointD((rect.west+rect.east)*0.5,(rect.south+rect.north)*0.5);
    // Existing Drape line builder and resource-upload thread, not a new
    // shader or a GPU allocation for every contour segment.
    dp::Batcher batcher(5000,5000);
    batcher.SetBatcherHash(static_cast<uint64_t>(BatcherBucket::Default));
    {
      dp::SessionGuard guard(context,batcher,
          [&property](dp::RenderState const & state,drape_ptr<dp::RenderBucket> && bucket) {
        property->m_buckets.emplace_back(state,std::move(bucket));
      });
      for(auto const index:batch.indices)
      {
        auto const & stroke=frame.strokes[index];
        m2::PointD const a(stroke.from.x,stroke.from.y),b(stroke.to.x,stroke.to.y);
        // LineShape operates on float local coordinates. Skip a segment
        // only if its two endpoints collapse at that actual precision.
        auto const localA=glsl::ToVec2(MapShape::ConvertToLocal(a,property->m_center,kShapeCoordScalar));
        auto const localB=glsl::ToVec2(MapShape::ConvertToLocal(b,property->m_center,kShapeCoordScalar));
        if(localA.x==localB.x && localA.y==localB.y) continue;
        LineViewParams params;
        params.m_tileCenter=property->m_center;
        params.m_depthTestEnabled=false;
        params.m_minVisibleScale=1;
        params.m_cap=dp::ButtCap;
        params.m_join=dp::BevelJoin;
        bool const major=stroke.kind==terrain::MapContourStroke::Kind::Major;
        params.m_width=major?2.0f:1.0f;
        params.m_color=dark?dp::Color(190,158,115,major?240:205):
                            dp::Color(125,83,47,major?240:205);
        m2::SharedSpline spline(std::vector<m2::PointD>{a,b});
        LineShape(spline,params).Draw(context,make_ref(&batcher),textures);
      }
    }
    if(!property->m_buckets.empty()) properties.push_back(std::move(property));
  }

  // Text is an independent bucket per accepted anchor, so a collision
  // can suppress one label without suppressing a whole contour batch.
  // Limit GPU work and keep order deterministic. Existing StaticLabel
  // shapes digits with the engine's font and real glyph pixel bounds.
  auto const count=std::min(frame.labels.size(),terrain::kMaxDisplayedContourLabels);
  for(std::size_t i=0;i<count;++i)
  {
    auto const & label=frame.labels[i];
    auto property=make_unique_dp<DrapeApiRenderProperty>();
    property->m_center=m2::PointD(label.position.x,label.position.y);
    dp::FontDecl const font(dark?dp::Color(223,193,147,255):dp::Color(110,72,37,255),
                            12.0f,dark?dp::Color(35,32,28,255):dp::Color(255,251,242,255));
    gui::StaticLabel::LabelResult result;
    property->m_contourLabelGlyphs=gui::StaticLabel::CacheStaticText(
        strings::to_string(label.elevationMeters),"\n",dp::Center,font,textures,result);
    if(result.m_buffer.empty()) continue;
    property->m_contourLabelBounds=m2::RectD(result.m_boundRect);
    for(auto & v:result.m_buffer) v.m_position=glsl::vec3(0,0,0);
    dp::Batcher batcher(512,512);
    batcher.SetBatcherHash(static_cast<uint64_t>(BatcherBucket::Default));
    {
      dp::SessionGuard guard(context,batcher,
          [&property](dp::RenderState const & state,drape_ptr<dp::RenderBucket> && bucket) {
        property->m_buckets.emplace_back(state,std::move(bucket));
      });
      dp::AttributeProvider provider(1,static_cast<uint32_t>(result.m_buffer.size()));
      provider.InitStream(0,gui::StaticLabel::Vertex::GetBindingInfo(),make_ref(result.m_buffer.data()));
      batcher.InsertListOfStrip(context,result.m_state,make_ref(&provider),dp::Batcher::VertexPerQuad);
    }
    if(!property->m_buckets.empty()) properties.push_back(std::move(property));
  }
}
}  // namespace df
