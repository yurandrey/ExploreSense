// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "frame_source.hpp"
#include <QQuickItem>
#include <QTimer>
#include <QMetaObject>

namespace es::quick
{
class MapItem : public QQuickItem
{
  Q_OBJECT
  Q_PROPERTY(QString sourceName READ sourceName CONSTANT)
  Q_PROPERTY(int presentedFrames READ frameCount NOTIFY diagnosticsChanged)
  Q_PROPERTY(int sourceStarts READ sourceStarts NOTIFY diagnosticsChanged)
  Q_PROPERTY(QString graphicsStatus READ graphicsStatus NOTIFY diagnosticsChanged)
public:
  explicit MapItem(QQuickItem * parent=nullptr);
  ~MapItem() override;
  QString sourceName() const { return m_source->name(); }
  int frameCount() const { return m_frames; }
  int sourceStarts() const { return m_starts; }
  bool realMapReady() const { return m_started && m_source->realMapReady(); }
  int drawScale() const { return m_started?m_source->drawScale():0; }
  QPointF mapCenter() const { return m_started?m_source->mapCenter():QPointF(); }
  QString graphicsStatus() const { return m_status; }
  Q_INVOKABLE void recreateSource();
  Q_INVOKABLE void pan(double dx,double dy);
  Q_INVOKABLE void zoom(double factor,double x,double y);
  Q_INVOKABLE void rotate(double degrees);
signals:
  void diagnosticsChanged();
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
  int m_frames=0,m_starts=0;
  QString m_status=QStringLiteral("Waiting for GL");
  int m_lastReportedFrames=-1;
};
}
