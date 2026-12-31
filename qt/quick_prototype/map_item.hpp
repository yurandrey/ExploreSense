// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "frame_source.hpp"
#include <QQuickItem>
#include <QTimer>
#include <QMetaObject>

namespace es::quick
{
class MapItem final : public QQuickItem
{
  Q_OBJECT
  Q_PROPERTY(QString sourceName READ sourceName CONSTANT)
public:
  explicit MapItem(QQuickItem * parent=nullptr);
  ~MapItem() override;
  QString sourceName() const { return m_source->name(); }
  int frameCount() const { return m_frames; }
  Q_INVOKABLE void pan(double dx,double dy);
  Q_INVOKABLE void zoom(double factor,double x,double y);
  Q_INVOKABLE void rotate(double degrees);
protected:
  QSGNode * updatePaintNode(QSGNode * previous,UpdatePaintNodeData *) override;
  void releaseResources() override;
private:
  void stop();
  std::unique_ptr<FrameSource> m_source;
  QTimer m_timer;
  QMetaObject::Connection m_invalidation;
  QSize m_size;
  double m_scale=1;
  bool m_started=false;
  int m_frames=0;
};
}
