// SPDX-License-Identifier: GPL-3.0-or-later
#include "frame_source.hpp"
#include <QOffscreenSurface>
#include <QOpenGLFramebufferObject>
#include <QOpenGLExtraFunctions>
#include <QSurface>
#include <algorithm>
#include <cmath>
#include <numbers>
#include <utility>

namespace es::quick
{
namespace
{
QString g_resources, g_scratch;
// Test actual context sharing with a deliberately asymmetric color fixture.
// Separate context, no generated CPU image and no map data dependency.
class Fixture final : public FrameSource
{
public:
  ~Fixture() override { stop(); }
  QString name() const override { return QStringLiteral("GPU fixture — not a map"); }
  bool start(QOpenGLContext & consumer, QSize, qreal) override
  {
    m_consumer = &consumer;
    m_surface = std::make_unique<QOffscreenSurface>(consumer.screen());
    m_surface->setFormat(consumer.format());
    m_surface->create();
    m_producer = std::make_unique<QOpenGLContext>();
    m_producer->setFormat(consumer.format());
    m_producer->setShareContext(&consumer);
    if (!m_surface->isValid() || !m_producer->create() ||
        !QOpenGLContext::areSharing(&consumer, m_producer.get()))
    { stop(); return false; }
    m_dirty=true;
    return true;
  }
  void stop() override
  {
    auto * previous = QOpenGLContext::currentContext();
    auto * surface = previous ? previous->surface() : nullptr;
    if (m_producer && m_frame && m_producer->makeCurrent(m_surface.get()))
    {
      m_frame.reset();
      m_producer->doneCurrent();
    }
    m_frame.reset();
    if (previous && previous != m_producer.get() && surface)
      previous->makeCurrent(surface);
    m_producer.reset();
    m_surface.reset();
    m_consumer = nullptr;
    m_dirty=true;
  }
  void resize(QSize) override {}
  bool visit(Visitor const & visitor) override
  {
    if (!m_consumer || QOpenGLContext::currentContext() != m_consumer)
      return false;
    if (!m_dirty && m_frame && m_frame->isValid())
      return visitor(m_frame->texture(),m_frame->size(),m_sequence);
    auto * surface = m_consumer->surface();
    if (!surface || !m_producer->makeCurrent(m_surface.get()))
      return false;
    auto * gl = m_producer->extraFunctions();
    if (!m_frame) m_frame = std::make_unique<QOpenGLFramebufferObject>(256, 256);
    bool valid = m_frame->isValid();
    if (valid)
    {
      m_frame->bind();
      gl->glDisable(GL_DEPTH_TEST);
      gl->glEnable(GL_SCISSOR_TEST);
      auto clear = [gl](int x, int y, int w, int h, float r, float g, float b)
      {
        gl->glScissor(x,y,w,h);
        gl->glClearColor(r,g,b,1);
        gl->glClear(GL_COLOR_BUFFER_BIT);
      };
      clear(0,128,128,128,1,0,0);
      clear(128,128,128,128,0,1,0);
      clear(0,0,128,128,0,0,1);
      clear(128,0,128,128,1,1,0);
      // An asymmetric directional marker distinguishes rotation from pan.
      // Draw in the producer context, not as a QML overlay: this also
      // verifies that the command reached the actual GPU frame source.
      int const cx=128+int(std::lround(m_x)),cy=128+int(std::lround(m_y));
      double const angle=m_angle*std::numbers::pi/180.0;
      double const dx=std::sin(angle),dy=std::cos(angle);
      int const length=std::max(10,int(std::lround(28*m_zoom)));
      auto stroke=[&](int ax,int ay,int bx,int by,int width,float r,float g,float b)
      {
        int const steps=std::max(std::abs(bx-ax),std::abs(by-ay));
        for(int i=0;i<=steps;++i)
        {
          double const t=steps?double(i)/steps:0;
          int const x=int(std::lround(ax+(bx-ax)*t));
          int const y=int(std::lround(ay+(by-ay)*t));
          clear(x-width/2,y-width/2,width,width,r,g,b);
        }
      };
      int const tx=cx+int(std::lround(length*dx)),ty=cy+int(std::lround(length*dy));
      int const neckX=cx+int(std::lround((length-6)*dx));
      int const neckY=cy+int(std::lround((length-6)*dy));
      int const wingX=int(std::lround(5*dy)),wingY=int(std::lround(-5*dx));
      for(int pass=0;pass<2;++pass)
      {
        int const w=pass?3:7;
        float const v=pass?1.0f:0.0f;
        stroke(cx,cy,tx,ty,w,v,v,v);
        stroke(tx,ty,neckX+wingX,neckY+wingY,w,v,v,v);
        stroke(tx,ty,neckX-wingX,neckY-wingY,w,v,v,v);
        clear(cx-(pass?3:5),cy-(pass?3:5),pass?6:10,pass?6:10,v,v,v);
      }
      // Distinct magenta tip is an exact screenshot-test landmark.
      clear(tx-2,ty-2,5,5,1,0,1);
      gl->glDisable(GL_SCISSOR_TEST);
      gl->glFinish();
      m_frame->release();
    }
    m_producer->doneCurrent();
    if (!m_consumer->makeCurrent(surface)) return false;
    if (!valid) return false;
    m_dirty=false;
    ++m_sequence;
    return visitor(m_frame->texture(),m_frame->size(),m_sequence);
  }
  void pan(double dx,double dy) override
  { m_x=std::clamp(m_x+dx,-124.0,124.0);m_y=std::clamp(m_y-dy,-124.0,124.0);m_dirty=true; }
  void zoom(double factor,double,double) override
  { m_zoom=std::clamp(m_zoom*factor,.25,1.0);m_dirty=true; }
  void rotate(double degrees) override
  { m_angle=std::remainder(m_angle+degrees,360.0);m_dirty=true; }
private:
  QOpenGLContext * m_consumer=nullptr;
  std::unique_ptr<QOffscreenSurface> m_surface;
  std::unique_ptr<QOpenGLContext> m_producer;
  std::unique_ptr<QOpenGLFramebufferObject> m_frame;
  double m_x=0,m_y=0,m_zoom=1,m_angle=0;
  bool m_dirty=true;
  uint64_t m_sequence=0;
};
}
std::unique_ptr<FrameSource> makeFixture() { return std::make_unique<Fixture>(); }
void selectDrape(QString resources,QString scratch)
{ g_resources=std::move(resources);g_scratch=std::move(scratch); }
std::unique_ptr<FrameSource> makeSelectedSource()
{
#ifdef ES_QUICK_DRAPE
  if (!g_resources.isEmpty()) return makeDrape(g_resources,g_scratch);
#endif
  return makeFixture();
}
}
