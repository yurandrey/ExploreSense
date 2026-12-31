#pragma once

#include "drape/graphics_context_factory.hpp"
#include "qt/qt_common/qtoglcontext.hpp"

#include <QtGui/QOpenGLContext>

#include <memory>

namespace qt
{
namespace common
{
class QtOGLContextFactory : public dp::GraphicsContextFactory
{
public:
  QtOGLContextFactory(QOpenGLContext * rootContext, QSize initialSize = {});
  ~QtOGLContextFactory() override;

  void PrepareToShutdown();

  bool AcquireFrame();
  bool VisitFrame(std::function<bool(GLuint, QSize, uint64_t)> const & visitor);
  GLuint GetTextureHandle() const;
  QRectF const & GetTexRect() const;

  // dp::GraphicsContextFactory overrides:
  dp::GraphicsContext * GetDrawContext() override;
  dp::GraphicsContext * GetResourcesUploadContext() override;
  bool IsDrawContextCreated() const override { return m_drawContext != nullptr; }
  bool IsUploadContextCreated() const override { return m_uploadContext != nullptr; }

private:
  std::unique_ptr<QOffscreenSurface> CreateSurface();

  QOpenGLContext * m_rootContext;
  QSize m_initialSize;
  // Published only after construction on the Drape renderer thread.
  std::atomic<QtRenderOGLContext *> m_visitContext{nullptr};
  std::unique_ptr<QtRenderOGLContext> m_drawContext;
  std::unique_ptr<QOffscreenSurface> m_drawSurface;
  std::unique_ptr<QtUploadOGLContext> m_uploadContext;
  std::unique_ptr<QOffscreenSurface> m_uploadSurface;
  bool m_preparedToShutdown = false;
};
}  // namespace common
}  // namespace qt
