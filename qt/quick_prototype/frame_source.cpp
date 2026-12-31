// SPDX-License-Identifier: GPL-3.0-or-later
#include "frame_source.hpp"
#include <QOffscreenSurface>
#include <QOpenGLFramebufferObject>
#include <QOpenGLExtraFunctions>
#include <QSurface>
#include <algorithm>
#include <cmath>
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
      // A movable marker makes input visible while remaining deterministic.
      clear(std::clamp(124+int(m_x),0,248),std::clamp(124+int(m_y),0,248),
            std::clamp(int(8*m_zoom),2,8),8,1,1,1);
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
  void rotate(double degrees) override { m_x=std::clamp(m_x+degrees,-124.0,124.0);m_dirty=true; }
private:
  QOpenGLContext * m_consumer=nullptr;
  std::unique_ptr<QOffscreenSurface> m_surface;
  std::unique_ptr<QOpenGLContext> m_producer;
  std::unique_ptr<QOpenGLFramebufferObject> m_frame;
  double m_x=0,m_y=0,m_zoom=1;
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
