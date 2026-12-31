// SPDX-License-Identifier: GPL-3.0-or-later
#include "frame_source.hpp"
#include "qt/qt_common/qtoglcontextfactory.hpp"
#include "map/framework.hpp"
#include "platform/platform.hpp"
#include "base/file_name_utils.hpp"
#include <QDebug>
#include "drape_frontend/gui/skin.hpp"
#include <numbers>
#include <cmath>

namespace es::quick
{
namespace
{
class DrapeSource final : public FrameSource
{
public:
  DrapeSource(QString const & resources,QString const & scratch)
  {
    auto & platform=GetPlatform();
#ifdef ES_QUICK_ANDROID_MAP_APP
    if(platform.ResourcesDir()!=resources.toStdString() ||
        platform.WritableDir()!=base::AddSlashIfNeeded(scratch.toStdString()))
      qFatal("Android map host resource/workspace mismatch");
#else
    platform.SetResourceDir(resources.toStdString());
    platform.SetWritableDirForTests(scratch.toStdString());
    platform.SetSettingsDir(scratch.toStdString());
#endif
    platform.SetupMeasurementSystem();
    m_framework=std::make_unique<Framework>(FrameworkParams(false));
    m_framework->DrivingMapModeSetTraffic(false);
#ifdef ES_QUICK_ANDROID_MAP_APP
    if(!realMapReady()) qFatal("Bundled World/WorldCoasts did not register; no fixture fallback");
    qInfo("ExploreSense Quick Map: real World and WorldCoasts registered");
#endif
  }
  ~DrapeSource() override { stop(); }
  QString name() const override { return QStringLiteral("Drape — local map"); }
  bool isRealMap() const override { return true; }
  bool realMapReady() const override
  { return m_framework->IsCountryLoadedByName("World") && m_framework->IsCountryLoadedByName("WorldCoasts"); }
  int drawScale() const override { return m_framework->GetDrawScale(); }
  QPointF mapCenter() const override
  { auto const & p=m_framework->GetViewportCenter();return {p.x,p.y}; }
  bool start(QOpenGLContext & consumer,QSize size,qreal scale) override
  {
    if (!consumer.isValid() || consumer.format().majorVersion()<3) return false;
    m_factory.reset(new qt::common::QtOGLContextFactory(&consumer, size));
    Framework::DrapeCreationParams params;
    params.m_apiVersion=dp::ApiVersion::OpenGLES3;
    params.m_surfaceWidth=size.width();
    params.m_surfaceHeight=size.height();
    params.m_visualScale=static_cast<float>(scale);
    m_skin=std::make_unique<gui::Skin>(gui::ResolveGuiSkinFile("walking"),scale);
    m_skin->Resize(size.width(),size.height());
    m_skin->ForEach([&](gui::EWidget widget,gui::Position const & pos)
    { params.m_widgetsInitInfo[widget]=pos; });
    m_framework->CreateDrapeEngine(make_ref(m_factory),std::move(params));
    m_framework->EnterForeground();
    // CreateDrapeEngine already calls LoadViewport(), with ShowAll as
    // its first-start fallback. EnterBackground saves the last valid view.
    // Do not overwrite the restored camera or the accumulated rotation.
    return true;
  }
  void stop() override
  {
    if (!m_factory) return;
    m_framework->EnterBackground();
    m_framework->SetRenderingDisabled(true);
    m_factory->PrepareToShutdown();
    m_framework->DestroyDrapeEngine();
    m_factory.reset();
    m_skin.reset();
  }
  void resize(QSize size) override
  {
    if (!m_factory) return;
    m_framework->OnSize(size.width(),size.height());
    m_skin->Resize(size.width(),size.height());
    gui::TWidgetsLayoutInfo layout;
    m_skin->ForEach([&](gui::EWidget widget,gui::Position const & pos)
    { layout[widget]=pos.m_pixelPivot; });
    m_framework->SetWidgetLayout(std::move(layout));
  }
  bool visit(Visitor const & visitor) override
  { return m_factory && m_factory->VisitFrame(visitor); }
  void pan(double dx,double dy) override
  {
    // FrameSource pan is a screen-space finger/content displacement.
    // Framework::Scroll is a camera scroll (UserEventStream::OnScroll
    // moves the screen by the negative of its parameters).
    if(m_factory) m_framework->Scroll(-dx,-dy);
  }
  void zoom(double factor,double x,double y) override
  { if(m_factory) m_framework->Scale(factor,m2::PointD(x,y),false); }
  void rotate(double degrees) override
  {
    m_angle=std::remainder(m_angle+degrees,360.0);
    if(m_factory) m_framework->Rotate(m_angle*std::numbers::pi/180.0,false);
  }
private:
  std::unique_ptr<Framework> m_framework;
  drape_ptr<qt::common::QtOGLContextFactory> m_factory;
  std::unique_ptr<gui::Skin> m_skin;
  double m_angle=0;
};
}
std::unique_ptr<FrameSource> makeDrape(QString const & resources,QString const & scratch)
{ return std::make_unique<DrapeSource>(resources,scratch); }
}
