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
// Qt owns the scene graph node; its FBO belongs to the consumer context.
// The producer can resize or recycle its textures immediately after blit.
struct TextureNode final : QSGSimpleTextureNode
{
  std::unique_ptr<QOpenGLFramebufferObject> target;
  bool hasFrame=false;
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
  gl->glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING,&read);
  gl->glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING,&draw);
  auto const scissor=gl->glIsEnabled(GL_SCISSOR_TEST);
  gl->glDisable(GL_SCISSOR_TEST);
  GLuint fbo=0;
  gl->glGenFramebuffers(1,&fbo);
  gl->glBindFramebuffer(GL_READ_FRAMEBUFFER,fbo);
  gl->glFramebufferTexture2D(GL_READ_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,source,0);
  gl->glBindFramebuffer(GL_DRAW_FRAMEBUFFER,target.handle());
  bool const ok=gl->glCheckFramebufferStatus(GL_READ_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE &&
      gl->glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE;
  if(ok)
  {
    gl->glBlitFramebuffer(0,0,extent.width(),extent.height(),0,0,target.width(),target.height(),
                          GL_COLOR_BUFFER_BIT,GL_LINEAR);
    gl->glFinish();
  }
  gl->glBindFramebuffer(GL_READ_FRAMEBUFFER,static_cast<GLuint>(read));
  gl->glBindFramebuffer(GL_DRAW_FRAMEBUFFER,static_cast<GLuint>(draw));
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
      stop();
      m_status=QStringLiteral("Suspended");
      emit diagnosticsChanged();
    }
    else if(state==Qt::ApplicationActive) update();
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
{ if(m_started && std::isfinite(degrees)) m_source->rotate(degrees); }

QSGNode * MapItem::updatePaintNode(QSGNode * previous,UpdatePaintNodeData *)
{
  // Deliberately use the basic loop for this first experiment: the existing
  // Drape Framework and offscreen surface creation require the GUI thread.
  if(QThread::currentThread()!=QGuiApplication::instance()->thread())
    qFatal("Prototype requires QSG_RENDER_LOOP=basic");
  auto * context=QOpenGLContext::currentContext();
  if(!context || !window() || width()<1 || height()<1) return previous;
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
    gl->glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING,&read);
    gl->glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING,&draw);
    bool const ok=node->initialize(window(),size);
    gl->glBindFramebuffer(GL_READ_FRAMEBUFFER,static_cast<GLuint>(read));
    gl->glBindFramebuffer(GL_DRAW_FRAMEBUFFER,static_cast<GLuint>(draw));
    if(!ok) { delete node;return nullptr; }
  }
  node->setRect(boundingRect());
  bool const ready=m_source->visit([&](GLuint texture,QSize extent)
  { return copyTexture(texture,extent,*node->target); });
  if(ready)
  {
    node->hasFrame=true;
    ++m_frames;
    node->markDirty(QSGNode::DirtyMaterial);
  }
  else if(!node->hasFrame)
  { delete node;return nullptr; }
  return node;
}
}
