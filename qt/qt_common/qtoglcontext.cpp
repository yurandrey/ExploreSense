#include "qt/qt_common/qtoglcontext.hpp"

#include "base/assert.hpp"
#include "base/logging.hpp"
#include "base/macros.hpp"
#include "base/math.hpp"

#include "drape/gl_functions.hpp"

#include <memory>

namespace qt
{
namespace common
{
QtRenderOGLContext::QtRenderOGLContext(QOpenGLContext * rootContext, QOffscreenSurface * surface, QSize initialSize)
  : m_surface(surface)
  , m_initialSize(initialSize)
  , m_ctx(std::make_unique<QOpenGLContext>())
  , m_isContextAvailable(false)
{
  m_ctx->setFormat(rootContext->format());
  m_ctx->setShareContext(rootContext);
  m_ctx->create();
  CHECK(m_ctx->isValid(), ());
}

void QtRenderOGLContext::Present()
{
  GLFunctions::glFinish();

  std::lock_guard<std::mutex> lock(m_frameMutex);
  std::swap(m_frontFrame, m_backFrame);
  m_frontFrameRect = m_frameRect;
  m_frontSequence = ++m_sequence;
  m_frameUpdated = true;
}

void QtRenderOGLContext::MakeCurrent()
{
  CHECK(m_ctx->makeCurrent(m_surface), ());
  m_isContextAvailable = true;
  // A Quick offscreen surface has no drawable default framebuffer.
  // Allocate the first target before Drape's initial RenderEmptyFrame().
  if (!m_backFrame && !m_initialSize.isEmpty())
    Resize(static_cast<uint32_t>(m_initialSize.width()), static_cast<uint32_t>(m_initialSize.height()));
}

void QtRenderOGLContext::DoneCurrent()
{
  m_isContextAvailable = false;
  m_ctx->doneCurrent();
}

void QtRenderOGLContext::SetFramebuffer(ref_ptr<dp::BaseFramebuffer> framebuffer)
{
  if (framebuffer)
    framebuffer->Bind();
  else if (m_backFrame != nullptr)
    m_backFrame->bind();
}

void QtRenderOGLContext::Resize(uint32_t w, uint32_t h)
{
  CHECK(m_isContextAvailable, ());

  // This function can't be called inside BeginRendering - EndRendering.
  std::lock_guard lock(m_frameMutex);

  auto const nw = static_cast<int>(math::NextPowOf2(w));
  auto const nh = static_cast<int>(math::NextPowOf2(h));

  if (nw <= m_width && nh <= m_height && m_backFrame != nullptr)
  {
    m_frameRect = QRectF(0.0, 0.0, w / static_cast<float>(m_width), h / static_cast<float>(m_height));
    return;
  }

  m_width = nw;
  m_height = nh;
  // No acquired frame is valid after reallocating its storage.
  m_frameUpdated = false;
  m_acquiredFrameRect = {};
  m_acquiredSequence = 0;
  m_frontSequence = 0;
  m_frameRect = QRectF(0.0, 0.0, w / static_cast<float>(m_width), h / static_cast<float>(m_height));

  m_backFrame = std::make_unique<QOpenGLFramebufferObject>(QSize(m_width, m_height), QOpenGLFramebufferObject::Depth);
  m_frontFrame = std::make_unique<QOpenGLFramebufferObject>(QSize(m_width, m_height), QOpenGLFramebufferObject::Depth);
  m_acquiredFrame =
      std::make_unique<QOpenGLFramebufferObject>(QSize(m_width, m_height), QOpenGLFramebufferObject::Depth);
}

bool QtRenderOGLContext::AcquireFrame()
{
  if (!m_isContextAvailable)
    return false;

  std::lock_guard lock(m_frameMutex);
  // Render current acquired frame.
  if (!m_frameUpdated)
    return true;

  // Update acquired frame.
  m_acquiredFrameRect = m_frontFrameRect;
  m_acquiredSequence = m_frontSequence;
  std::swap(m_acquiredFrame, m_frontFrame);
  m_frameUpdated = false;

  return true;
}

bool QtRenderOGLContext::VisitFrame(std::function<bool(GLuint, QSize, uint64_t)> const & visitor)
{
  if (!m_isContextAvailable || !visitor)
    return false;
  std::lock_guard lock(m_frameMutex);
  if (m_frameUpdated)
  {
    m_acquiredFrameRect = m_frontFrameRect;
    m_acquiredSequence = m_frontSequence;
    std::swap(m_acquiredFrame, m_frontFrame);
    m_frameUpdated = false;
  }
  if (!m_acquiredFrame || m_acquiredFrameRect.isEmpty() || m_acquiredSequence == 0)
    return false;
  auto const extent = QSize(qRound(m_acquiredFrameRect.width() * m_acquiredFrame->width()),
                            qRound(m_acquiredFrameRect.height() * m_acquiredFrame->height()));
  // The consumer must finish reading this texture on the GPU before return.
  // Resize and buffer rotation cannot recycle it while the lock is held.
  return visitor(m_acquiredFrame->texture(), extent, m_acquiredSequence);
}

QRectF const & QtRenderOGLContext::GetTexRect() const
{
  return m_acquiredFrameRect;
}

GLuint QtRenderOGLContext::GetTextureHandle() const
{
  if (!m_acquiredFrame)
    return 0;

  CHECK(!m_acquiredFrame->isBound(), ());
  return m_acquiredFrame->texture();
}

QtUploadOGLContext::QtUploadOGLContext(QOpenGLContext * rootContext, QOffscreenSurface * surface)
  : m_surface(surface)
  , m_ctx(std::make_unique<QOpenGLContext>())
{
  m_ctx->setFormat(rootContext->format());
  m_ctx->setShareContext(rootContext);
  m_ctx->create();
  CHECK(m_ctx->isValid(), ());
}

void QtUploadOGLContext::MakeCurrent()
{
  m_ctx->makeCurrent(m_surface);
}

void QtUploadOGLContext::DoneCurrent()
{
  m_ctx->doneCurrent();
}

void QtUploadOGLContext::Present()
{
  CHECK(false, ());
}

void QtUploadOGLContext::SetFramebuffer(ref_ptr<dp::BaseFramebuffer>)
{
  CHECK(false, ());
}
}  // namespace common
}  // namespace qt
