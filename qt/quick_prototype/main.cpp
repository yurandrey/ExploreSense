// SPDX-License-Identifier: GPL-3.0-or-later
#include "map_item.hpp"
#include <QGuiApplication>
#include <QQmlApplicationEngine>
#include <QQuickWindow>
#include <QSGRendererInterface>
#include <QSurfaceFormat>
#include <QQuickStyle>
#include <QTemporaryDir>
#include <QDir>
#include <QFileInfo>
#include <QTimer>
#include <QImage>
#include <QColor>
#include <QDebug>
#include <QtQml/qqml.h>
#include <cmath>

using es::quick::MapItem;

int main(int argc,char ** argv)
{
  // First capability experiment, not the final rendering backend decision.
  qputenv("QSG_RENDER_LOOP","basic");
  QQuickWindow::setGraphicsApi(QSGRendererInterface::OpenGL);
  QSurfaceFormat format;
#if defined(Q_OS_LINUX) || defined(Q_OS_ANDROID)
  format.setRenderableType(QSurfaceFormat::OpenGLES);
  format.setVersion(3,0);
#else
  format.setRenderableType(QSurfaceFormat::OpenGL);
  format.setProfile(QSurfaceFormat::CoreProfile);
  format.setVersion(3,2);
#endif
  format.setDepthBufferSize(16);
  format.setStencilBufferSize(8);
  QSurfaceFormat::setDefaultFormat(format);
  QGuiApplication app(argc,argv);
  QQuickStyle::setStyle("Basic");
  app.setApplicationName("ExploreSense Quick prototype");
  auto args=app.arguments();
  bool const smoke=args.contains("--smoke");
  QTemporaryDir scratch;
  if(!scratch.isValid()) return 2;
  int const drape=args.indexOf("--drape");
  if(drape>=0)
  {
#ifdef ES_QUICK_DRAPE
    if(smoke || drape+1>=args.size() || !QFileInfo(QDir(args[drape+1]).filePath("classificator.txt")).isFile())
    { qCritical()<<"--drape requires an existing complete resources directory, without --smoke";return 2; }
    QString const resources=QDir(args[drape+1]).absolutePath();
    qputenv("MWM_WRITABLE_DIR",scratch.path().toUtf8());
    qputenv("MWM_RESOURCES_DIR",resources.toUtf8());
    es::quick::selectDrape(resources,scratch.path());
#else
    qCritical()<<"This standalone build contains the GPU fixture only";return 2;
#endif
  }
  qmlRegisterType<MapItem>("ExploreSense.Prototype",1,0,"MapSurface");
  QQmlApplicationEngine engine;
  engine.load(QUrl("qrc:/Main.qml"));
  if(engine.rootObjects().size()!=1) return 2;
  auto * window=qobject_cast<QQuickWindow *>(engine.rootObjects().front());
  if(!window) return 2;
  if(smoke)
  {
    auto * map=window->findChild<MapItem *>("map");
    if(!map) return 2;
    // Diagnostic readback only in smoke mode, never in the frame path.
    // Verify actual composition, orientation, and responsive resize.
    auto verify=[window,map] {
      QImage const image=window->grabWindow();
      if(image.isNull() || map->frameCount()<1) return false;
      auto matches=[&](double x,double y,QColor expected)
      {
        auto p=map->mapToScene(QPointF(x*map->width(),y*map->height()));
        int const px=qRound(p.x()*image.width()/window->width());
        int const py=qRound(p.y()*image.height()/window->height());
        if(!image.rect().contains(px,py)) return false;
        QColor const actual=image.pixelColor(px,py);
        return std::abs(actual.red()-expected.red())<12 &&
            std::abs(actual.green()-expected.green())<12 &&
            std::abs(actual.blue()-expected.blue())<12;
      };
      return matches(.25,.25,Qt::red) && matches(.75,.25,Qt::green) &&
          matches(.25,.75,Qt::blue) && matches(.75,.75,Qt::yellow);
    };
    QTimer::singleShot(2000,&app,[&app,window,map,verify] {
      if(!verify()) { qCritical()<<"GPU fixture composition failed (wide)";app.exit(3);return; }
      int const before=map->frameCount();
      window->resize(390,780);
      QTimer::singleShot(1500,&app,[&app,map,verify,before] {
        if(map->frameCount()<=before || !verify())
        { qCritical()<<"GPU fixture composition failed (compact)";app.exit(4);return; }
        int const starts=map->sourceStarts(),frames=map->frameCount();
        map->recreateSource();
        QTimer::singleShot(1500,&app,[&app,map,verify,starts,frames]{
          if(map->sourceStarts()<=starts || map->frameCount()<=frames || !verify())
          { qCritical()<<"GPU producer recreation failed";app.exit(6);return; }
          qInfo()<<"ExploreSense Quick smoke: GPU texture, orientation, layout and producer recreation PASS";
          app.exit(0);
        });
      });
    });
    QTimer::singleShot(15000,&app,[&app]{app.exit(5);});
  }
  return app.exec();
}
