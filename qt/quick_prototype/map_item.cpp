// SPDX-License-Identifier: GPL-3.0-or-later
#include "map_item.hpp"
#include <QQuickWindow>
#include <QQuickOpenGLUtils>
#include <QDebug>
#include <QSGSimpleTextureNode>
#include <QSGTexture>
#include <QOpenGLExtraFunctions>
#include <QOpenGLFramebufferObject>
#include <QThread>
#include <QGuiApplication>
#include <QSurfaceFormat>
#include <QSurface>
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
struct TextureNode final : QSGNode
{
  std::unique_ptr<QOpenGLFramebufferObject> target;
  QSGSimpleTextureNode * image=nullptr;
  ~TextureNode() override
  {
    // fromNative wraps but does not own the GL texture. Destroy its
    // scene graph/RHI wrapper before releasing the backing FBO.
    if(image) { removeChildNode(image);delete image; }
    target.reset();
  }
  bool hasFrame=false;
  uint64_t sequence=0;
  int producerStart=0;
  bool initialize(QQuickWindow * window,QSize size)
  {
    target=std::make_unique<QOpenGLFramebufferObject>(size);
    if(!target->isValid()) return false;
    auto * wrapper=QNativeInterface::QSGOpenGLTexture::fromNative(target->texture(),window,size);
    if(!wrapper) return false;
    image=new QSGSimpleTextureNode;
    image->setTexture(wrapper);
    image->setOwnsTexture(true);
    image->setTextureCoordinatesTransform(QSGSimpleTextureNode::MirrorVertically);
    image->setFiltering(QSGTexture::Linear);
    appendChildNode(image);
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
  auto const readStatus=gl->glCheckFramebufferStatus(kReadFramebuffer);
  auto const drawStatus=gl->glCheckFramebufferStatus(kDrawFramebuffer);
  bool ok=readStatus==GL_FRAMEBUFFER_COMPLETE && drawStatus==GL_FRAMEBUFFER_COMPLETE;
  // A complete FBO does not establish that glBlitFramebuffer succeeded.
  // Check pre-existing errors too; do not mark a failed copy as presented.
  auto const setupError=gl->glGetError();
  ok=ok && setupError==GL_NO_ERROR;
  GLenum copyError=GL_NO_ERROR;
  if(ok)
  {
    gl->glBlitFramebuffer(0,0,extent.width(),extent.height(),0,0,target.width(),target.height(),
                          GL_COLOR_BUFFER_BIT,GL_LINEAR);
    gl->glFinish();
    copyError=gl->glGetError();
    ok=copyError==GL_NO_ERROR;
  }
  if(!ok)
  {
    // Keep diagnostic volume bounded even if a context fails persistently.
    static unsigned reports=0;
    if(reports++<20)
      qWarning()<<"Quick map GPU copy failed: FBO read/draw"<<readStatus<<drawStatus
                <<"setup/copy errors"<<setupError<<copyError;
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
    if(w && !m_source->isRealMap())
      m_invalidation=connect(w,&QQuickWindow::sceneGraphInvalidated,this,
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
    else if(state==Qt::ApplicationActive || state==Qt::ApplicationInactive)
    {
      m_timer.start();
      update();
    }
  });
  m_timer.setInterval(m_source->isRealMap()?100:33);
  connect(&m_timer,&QTimer::timeout,this,[this]
  {
    if(m_lastReportedFrames!=m_frames)
    {
      m_lastReportedFrames=m_frames;
      emit diagnosticsChanged();
    }
    if(window() && window()->isExposed() && isVisible() &&
        QGuiApplication::applicationState()!=Qt::ApplicationSuspended &&
        QGuiApplication::applicationState()!=Qt::ApplicationHidden)
    {
      if(m_source->isRealMap()) pollIsolatedMap();
      else update();
    }
  });
  m_timer.start();
}
MapItem::~MapItem() { stop(); }
void MapItem::stop()
{
  if(m_started) m_source->stop();
  m_started=false;m_size={};m_consumerContext=nullptr;
  m_lastIsolatedSequence=0;
  if(m_isolatedContext && QOpenGLContext::currentContext()==m_isolatedContext.get())
    m_isolatedContext->doneCurrent();
  m_isolatedContext.reset();
  m_isolatedSurface.reset();
}
// The isolated producer has no scene-graph resources. A Qt scene-graph
// teardown must not synchronously destroy it from the rendering callback.
void MapItem::releaseResources() { if(!m_source->isRealMap()) stop(); }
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

namespace
{
struct ImageNode final : QSGSimpleTextureNode
{
  int frame=-1;
};

// Use only the private context, never Qt Quick's GL state. The producer
// publishes a completed texture and protects it during the synchronous read.
// RGBA8888 rows are naturally aligned; convert GL bottom-up to Qt top-down.
QImage readPrivateFrame(GLuint texture,QSize size)
{
  if(!texture || size.isEmpty() || size.width()>1280 || size.height()>1280) return {};
  QImage image(size,QImage::Format_RGBA8888);
  if(image.isNull()) return {};
  auto * gl=QOpenGLContext::currentContext()->extraFunctions();
  for(int i=0;i<16 && gl->glGetError()!=GL_NO_ERROR;++i) {}
  GLuint fbo=0;
  gl->glGenFramebuffers(1,&fbo);
  gl->glBindFramebuffer(kReadFramebuffer,fbo);
  gl->glFramebufferTexture2D(kReadFramebuffer,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture,0);
  bool ok=gl->glCheckFramebufferStatus(kReadFramebuffer)==GL_FRAMEBUFFER_COMPLETE;
  if(ok)
  {
    gl->glPixelStorei(GL_PACK_ALIGNMENT,4);
    gl->glReadPixels(0,0,size.width(),size.height(),GL_RGBA,GL_UNSIGNED_BYTE,image.bits());
    ok=gl->glGetError()==GL_NO_ERROR;
  }
  gl->glBindFramebuffer(kReadFramebuffer,0);
  gl->glDeleteFramebuffers(1,&fbo);
  return ok?image.mirrored(false,true):QImage{};
}
}

void MapItem::pollIsolatedMap()
{
  if(!window() || !window()->isExposed() || width()<1 || height()<1) return;
  double const scale=std::min({window()->devicePixelRatio(),1280.0/width(),1280.0/height()});
  QSize const size(qMax(1,qRound(width()*scale)),qMax(1,qRound(height()*scale)));
  // Basic render loop, GUI timer outside scene graph synchronization.
  // Restore a previously current context if Qt kept one between frames.
  QPointer<QOpenGLContext> previous=QOpenGLContext::currentContext();
  auto * previousSurface=previous?previous->surface():nullptr;
  struct RestoreContext
  {
    QPointer<QOpenGLContext> previous;
    QSurface * surface;
    ~RestoreContext()
    {
      auto * current=QOpenGLContext::currentContext();
      if(current && current!=previous.data()) current->doneCurrent();
      if(previous && surface && QOpenGLContext::currentContext()!=previous.data())
        previous->makeCurrent(surface);
    }
  } restore{previous,previousSurface};

  if(!m_isolatedContext)
  {
    m_isolatedSurface=std::make_unique<QOffscreenSurface>(window()->screen());
    m_isolatedSurface->setFormat(QSurfaceFormat::defaultFormat());
    m_isolatedSurface->create();
    m_isolatedContext=std::make_unique<QOpenGLContext>();
    m_isolatedContext->setScreen(window()->screen());
    m_isolatedContext->setFormat(m_isolatedSurface->format());
    // Intentionally no setShareContext with the Qt Quick context.
    if(!m_isolatedSurface->isValid() || !m_isolatedContext->create() ||
       m_isolatedContext->format().majorVersion()<3 ||
       (previous && QOpenGLContext::areSharing(previous,m_isolatedContext.get())))
    {
      stop();
      m_status=QStringLiteral("Isolated GL initialization failed");
      emit diagnosticsChanged();return;
    }
  }
  if(!m_isolatedContext->makeCurrent(m_isolatedSurface.get()))
  {
    stop();m_status=QStringLiteral("Isolated GL unavailable");
    emit diagnosticsChanged();return;
  }
  if(!m_started)
  {
    if(!m_source->start(*m_isolatedContext,size,scale))
    {
      stop();m_status=QStringLiteral("Isolated producer failed");
      emit diagnosticsChanged();return;
    }
    m_started=true;m_size=size;m_scale=scale;++m_starts;
    m_status=QStringLiteral("Isolated GL · diagnostic CPU bridge");
    emit diagnosticsChanged();
  }
  if(m_size!=size) { m_source->resize(size);m_size=size; }
  m_scale=scale;
  if(QOpenGLContext::currentContext()!=m_isolatedContext.get()) return;
  m_source->visit([&](GLuint texture,QSize extent,uint64_t sequence)
  {
    if(!sequence || sequence==m_lastIsolatedSequence) return true;
    auto image=readPrivateFrame(texture,extent);
    if(image.isNull()) return false;
    m_latestImage=std::move(image);
    m_lastIsolatedSequence=sequence;
    ++m_frames;
    update();
    return true;
  });
  m_isolatedContext->doneCurrent();
}

QSGNode * MapItem::paintIsolatedMap(QSGNode * previous)
{
  auto * node=static_cast<ImageNode *>(previous);
  if(m_latestImage.isNull() || !window()) return previous;
  if(!node || node->frame!=m_frames)
  {
    // All uploads and native texture lifetime are owned by Qt Quick.
    auto * texture=window()->createTextureFromImage(m_latestImage,QQuickWindow::TextureIsOpaque);
    if(!texture) return previous;
    auto * next=new ImageNode;
    next->setTexture(texture);next->setOwnsTexture(true);
    next->setFiltering(QSGTexture::Linear);next->frame=m_frames;
    delete node;node=next;
  }
  node->setRect(boundingRect());
  return node;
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
  if(m_source->isRealMap()) return paintIsolatedMap(previous);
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
  // A scene graph context can change without a matching windowChanged.
  // Never keep a producer sharing the previous context.
  if(m_started && m_consumerContext!=context) stop();
  // Qt Quick's OpenGL renderer and external native texture operations
  // share state. Reset its common state on all exits after native work.
  struct ResetState
  {
    QOpenGLContext * context;
    ~ResetState()
    {
      if(QOpenGLContext::currentContext()==context)
        QQuickOpenGLUtils::resetOpenGLState();
    }
  } reset{context};
  if(!m_started)
  {
    if(!m_source->start(*context,size,scale))
    {
      m_status=QStringLiteral("Producer GL initialization failed");
      QMetaObject::invokeMethod(this,[this]{ emit diagnosticsChanged(); },Qt::QueuedConnection);
      return previous;
    }
    m_started=true;m_size=size;m_scale=scale;m_consumerContext=context;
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
  node->image->setRect(boundingRect());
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
    node->image->markDirty(QSGNode::DirtyMaterial);
    return true;
  });
  // A deliberate source restart need not destroy/recreate a valid
  // consumer texture every polling tick while the new producer warms up.
  // Retain its last complete frame at the same size. The generation
  // check above still requires a fresh copy from every new producer.
  if(!node->hasFrame)
  { delete node;return nullptr; }
  return node;
}
}
