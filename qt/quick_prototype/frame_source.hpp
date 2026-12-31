// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <QOpenGLContext>
#include <QSize>
#include <QPointF>
#include <QString>
#include <functional>
#include <cstdint>
#include <memory>

namespace es::quick
{
// Only the producer owns its GL texture. The visitor must complete its
// GPU read before returning. No QWidget, QML or pixel readback in this API.
class FrameSource
{
public:
  // Sequence is nonzero and identifies the pixels within a producer lifetime.
  using Visitor = std::function<bool(GLuint, QSize, uint64_t)>;
  virtual ~FrameSource() = default;
  virtual bool start(QOpenGLContext & consumer, QSize size, qreal scale) = 0;
  virtual void stop() = 0;
  virtual void resize(QSize size) = 0;
  virtual bool visit(Visitor const & visitor) = 0;
  virtual void pan(double dx, double dy) = 0;
  virtual void zoom(double factor, double x, double y) = 0;
  virtual void rotate(double degrees) = 0;
  virtual QString name() const = 0;
  virtual bool isRealMap() const { return false; }
  // Diagnostics only: fixture never claims map availability.
  virtual bool realMapReady() const { return false; }
  virtual int drawScale() const { return 0; }
  virtual QPointF mapCenter() const { return {}; }
};
std::unique_ptr<FrameSource> makeFixture();
#ifdef ES_QUICK_DRAPE
std::unique_ptr<FrameSource> makeDrape(QString const & resources, QString const & scratch);
#endif
void selectDrape(QString resources, QString scratch);
std::unique_ptr<FrameSource> makeSelectedSource();
}
