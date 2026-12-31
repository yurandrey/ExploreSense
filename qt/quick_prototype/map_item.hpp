// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "frame_source.hpp"
#include <QQuickItem>
#include <QTimer>
#include <QMetaObject>
#include <QPointer>
#include <QImage>
#include <QOffscreenSurface>

namespace es::quick
{
class MapItem : public QQuickItem
{
  Q_OBJECT
  Q_PROPERTY(QString sourceName READ sourceName CONSTANT)
  Q_PROPERTY(int presentedFrames READ frameCount NOTIFY diagnosticsChanged)
  Q_PROPERTY(int sourceStarts READ sourceStarts NOTIFY diagnosticsChanged)
  Q_PROPERTY(bool realMapReady READ realMapReady NOTIFY diagnosticsChanged)
  Q_PROPERTY(QString graphicsStatus READ graphicsStatus NOTIFY diagnosticsChanged)
  Q_PROPERTY(double rotationCommandDegrees READ rotationCommandDegrees NOTIFY rotationChanged)
  Q_PROPERTY(int rotationCommandCount READ rotationCommandCount NOTIFY rotationChanged)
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
  double rotationCommandDegrees() const { return m_rotationCommandDegrees; }
  int rotationCommandCount() const { return m_rotationCommandCount; }
  Q_INVOKABLE void recreateSource();
  Q_INVOKABLE void pan(double dx,double dy);
  Q_INVOKABLE void zoom(double factor,double x,double y);
  Q_INVOKABLE void rotate(double degrees);
signals:
  void diagnosticsChanged();
  void rotationChanged();
protected:
  QSGNode * updatePaintNode(QSGNode * previous,UpdatePaintNodeData *) override;
  void releaseResources() override;
private:
  void stop();
  void pollIsolatedMap();
  QSGNode * paintIsolatedMap(QSGNode * previous);
  std::unique_ptr<FrameSource> m_source;
  // Diagnostic bridge: map producer never shares the Qt Quick GL group.
  std::unique_ptr<QOffscreenSurface> m_isolatedSurface;
  std::unique_ptr<QOpenGLContext> m_isolatedContext;
  QImage m_latestImage;
  uint64_t m_lastIsolatedSequence=0;
  QTimer m_timer;
  QMetaObject::Connection m_invalidation;
  QSize m_size;
  QPointer<QOpenGLContext> m_consumerContext;
  double m_scale=1;
  bool m_started=false;
  int m_frames=0,m_starts=0;
  QString m_status=QStringLiteral("Waiting for GL");
  int m_lastReportedFrames=-1;
  double m_rotationCommandDegrees=0;
  int m_rotationCommandCount=0;
};
}
