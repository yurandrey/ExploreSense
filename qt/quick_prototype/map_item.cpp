// SPDX-License-Identifier: GPL-3.0-or-later
#include "map_item.hpp"
#include <QQuickWindow>
#include <QSGSimpleTextureNode>
#include <QSGTexture>
#include <QOpenGLExtraFunctions>
#include <QOpenGLFramebufferObject>
#include <QThread>
#include <QGuiApplication>
#include <algorithm>
#include <cmath>

namespace es::quick
{
namespace
{
// Core GL 3 / GLES 3 enums from the Khronos API. Qt on Android exposes
// glBlitFramebuffer through QOpenGLExtraFunctions but includes GLES2
// headers, which need not declare the corresponding enum macros.
constexpr GLenum kReadFramebuffer=0x8CA8;
constexpr GLenum kDrawFramebuffer=0x8CA9;
constexpr GLenum kReadFramebufferBinding=0x8CAA;
constexpr GLenum kDrawFramebufferBinding=0x8CA6;
#ifdef GL_READ_FRAMEBUFFER
static_assert(kReadFramebuffer==GL_READ_FRAMEBUFFER && kDrawFramebuffer==GL_DRAW_FRAMEBUFFER &&
              kReadFramebufferBinding==GL_READ_FRAMEBUFFER_BINDING &&
              kDrawFramebufferBinding==GL_DRAW_FRAMEBUFFER_BINDING);
#endif
// Qt owns the scene graph node; its FBO belongs to the consumer context.
// The producer can resize or recycle its textures immediately after blit.
struct TextureNode final : QSGSimpleTextureNode
{
  std::unique_ptr<QOpenGLFramebufferObject> target;
  bool hasFrame=false;
  uint64_t sequence=0;
  int producerStart=0;
  bool initialize(QQuickWindow * window,QSize size)
  {
    target=std::make_unique<QOpenGLFramebufferObject>(size);
    if(!target->isValid()) return false;
    auto * wrapper=QNativeInterface::QSGOpenGLTexture::fromNative(target->texture(),window,size);
    if(!wrapper) return false;
    setTexture(wrapper);
    setOwnsTexture(true);
    setTextureCoordinatesTransform(MirrorVertically);
    setFiltering(QSGTexture::Linear);
    return true;
  }
};
// One GPU-to-GPU copy. GL state restored, no glReadPixels or QImage in
// the normal frame path. Finish protects shared producer storage; a
// future optimized adapter can replace it with explicit fence ownership.
bool copyTexture(GLuint source,QSize extent,QOpenGLFramebufferObject const & target)
{
  if(!source || extent.isEmpty()) return false;
  auto * gl=QOpenGLContext::currentContext()->extraFunctions();
  GLint read=0,draw=0;
  gl->glGetIntegerv(kReadFramebufferBinding,&read);
  gl->glGetIntegerv(kDrawFramebufferBinding,&draw);
  auto const scissor=gl->glIsEnabled(GL_SCISSOR_TEST);
  gl->glDisable(GL_SCISSOR_TEST);
  GLuint fbo=0;
  gl->glGenFramebuffers(1,&fbo);
  gl->glBindFramebuffer(kReadFramebuffer,fbo);
  gl->glFramebufferTexture2D(kReadFramebuffer,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,source,0);
  gl->glBindFramebuffer(kDrawFramebuffer,target.handle());
  bool const ok=gl->glCheckFramebufferStatus(kReadFramebuffer)==GL_FRAMEBUFFER_COMPLETE &&
      gl->glCheckFramebufferStatus(kDrawFramebuffer)==GL_FRAMEBUFFER_COMPLETE;
  if(ok)
  {
    gl->glBlitFramebuffer(0,0,extent.width(),extent.height(),0,0,target.width(),target.height(),
                          GL_COLOR_BUFFER_BIT,GL_LINEAR);
    gl->glFinish();
  }
  gl->glBindFramebuffer(kReadFramebuffer,static_cast<GLuint>(read));
  gl->glBindFramebuffer(kDrawFramebuffer,static_cast<GLuint>(draw));
  gl->glDeleteFramebuffers(1,&fbo);
  if(scissor) gl->glEnable(GL_SCISSOR_TEST);
  return ok;
}
}

MapItem::MapItem(QQuickItem * parent):QQuickItem(parent),m_source(makeSelectedSource())
{
  setFlag(ItemHasContents,true);
  connect(this,&QQuickItem::windowChanged,this,[this](QQuickWindow * w)
  {
    disconnect(m_invalidation);
    stop();
    if(w) m_invalidation=connect(w,&QQuickWindow::sceneGraphInvalidated,this,
                                &MapItem::stop,Qt::DirectConnection);
  });
  connect(qGuiApp,&QGuiApplication::applicationStateChanged,this,[this](Qt::ApplicationState state)
  {
    // Test an explicit producer stop/restart as well as Qt's native
    // sceneGraphInvalidated path. No background frame generation.
    if(state==Qt::ApplicationSuspended || state==Qt::ApplicationHidden)
    {
      m_timer.stop();
      stop();
      m_status=QStringLiteral("Suspended");
      emit diagnosticsChanged();
    }
    else if(state==Qt::ApplicationActive)
    {
      m_timer.start();
      update();
    }
  });
  m_timer.setInterval(33);
  connect(&m_timer,&QTimer::timeout,this,[this]
  {
    if(m_lastReportedFrames!=m_frames)
    {
      m_lastReportedFrames=m_frames;
      emit diagnosticsChanged();
    }
    if(window() && window()->isExposed() && isVisible() &&
        QGuiApplication::applicationState()!=Qt::ApplicationSuspended &&
        QGuiApplication::applicationState()!=Qt::ApplicationHidden) update();
  });
  m_timer.start();
}
MapItem::~MapItem() { stop(); }
void MapItem::stop()
{
  if(m_started) m_source->stop();
  m_started=false;m_size={};
}
void MapItem::releaseResources() { stop(); }
void MapItem::recreateSource()
{
  // Same UI and QSG window, new producer context. This is not a test of
  // loss of Qt's own context; actual app suspend remains a separate test.
  stop();
  m_status=QStringLiteral("Recreating producer");
  emit diagnosticsChanged();
  update();
}
void MapItem::pan(double dx,double dy)
{ if(m_started && std::isfinite(dx) && std::isfinite(dy)) m_source->pan(dx*m_scale,dy*m_scale); }
void MapItem::zoom(double factor,double x,double y)
{
  if(m_started && std::isfinite(factor) && factor>0 && std::isfinite(x) && std::isfinite(y))
    m_source->zoom(std::clamp(factor,.25,4.0),x*m_scale,y*m_scale);
}
void MapItem::rotate(double degrees)
{
  if(!m_started || !std::isfinite(degrees) || degrees==0) return;
  double const delta=std::remainder(degrees,360.0);
  if(delta==0) return;
  m_source->rotate(delta);
  m_rotationCommandDegrees=std::remainder(m_rotationCommandDegrees+delta,360.0);
  ++m_rotationCommandCount;
  emit rotationChanged();
}

QSGNode * MapItem::updatePaintNode(QSGNode * previous,UpdatePaintNodeData *)
{
  // Deliberately use the basic loop for this first experiment: the existing
  // Drape Framework and offscreen surface creation require the GUI thread.
  if(QThread::currentThread()!=QGuiApplication::instance()->thread())
    qFatal("Prototype requires QSG_RENDER_LOOP=basic");
  // A queued scene update may outlive the suspend notification. Never
  // recreate a stopped producer until the application is visible again.
  auto const state=QGuiApplication::applicationState();
  if(state==Qt::ApplicationSuspended || state==Qt::ApplicationHidden)
    return previous;
  auto * context=QOpenGLContext::currentContext();
  if(!context || !window() || width()<1 || height()<1) return previous;
  if(context->format().majorVersion()<3)
  {
    m_status=QStringLiteral("GL 3 / GLES 3 required");
    QMetaObject::invokeMethod(this,[this]{ emit diagnosticsChanged(); },Qt::QueuedConnection);
    return previous;
  }
  double const scale=std::min({window()->devicePixelRatio(),4096.0/width(),4096.0/height()});
  QSize const size(qMax(1,qRound(width()*scale)),qMax(1,qRound(height()*scale)));
  if(!m_started)
  {
    if(!m_source->start(*context,size,scale))
    {
      m_status=QStringLiteral("Producer GL initialization failed");
      QMetaObject::invokeMethod(this,[this]{ emit diagnosticsChanged(); },Qt::QueuedConnection);
      return previous;
    }
    m_started=true;m_size=size;m_scale=scale;
    ++m_starts;
    m_status=QStringLiteral("GL %1.%2 · %3").arg(context->format().majorVersion())
        .arg(context->format().minorVersion()).arg(context->isOpenGLES()?"ES":"desktop");
  }
  if(m_size!=size)
  { m_source->resize(size);m_size=size; }
  m_scale=scale;
  auto * node=static_cast<TextureNode *>(previous);
  if(!node || node->target->size()!=size)
  {
    delete node;
    node=new TextureNode;
    auto * gl=context->extraFunctions();
    GLint read=0,draw=0;
    gl->glGetIntegerv(kReadFramebufferBinding,&read);
    gl->glGetIntegerv(kDrawFramebufferBinding,&draw);
    bool const ok=node->initialize(window(),size);
    gl->glBindFramebuffer(kReadFramebuffer,static_cast<GLuint>(read));
    gl->glBindFramebuffer(kDrawFramebuffer,static_cast<GLuint>(draw));
    if(!ok) { delete node;return nullptr; }
  }
  node->setRect(boundingRect());
  m_source->visit([&](GLuint texture,QSize extent,uint64_t sequence)
  {
    if(sequence==0) return false;
    if(node->hasFrame && node->producerStart==m_starts && node->sequence==sequence)
      return true; // Already copied: no GL work for unchanged pixels.
    if(!copyTexture(texture,extent,*node->target)) return false;
    node->hasFrame=true;
    node->producerStart=m_starts;
    node->sequence=sequence;
    ++m_frames;
    node->markDirty(QSGNode::DirtyMaterial);
    return true;
  });
  if(!node->hasFrame || node->producerStart!=m_starts)
  { delete node;return nullptr; }
  return node;
}
}
