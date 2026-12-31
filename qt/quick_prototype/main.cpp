// SPDX-License-Identifier: GPL-3.0-or-later
#include "map_item.hpp"
#include "qt_host_task_loop.hpp"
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
#include <QSet>
#include <QLineF>
#include <QElapsedTimer>
#include <memory>
#ifdef ES_QUICK_ANDROID_MAP_APP
#include <QJniObject>
#include <QCoreApplication>
#include "platform/qt_android_host.hpp"
#endif

using es::quick::MapItem;
#ifdef ES_QUICK_ANDROID_MAP_APP
// Export a distinct build marker for the final stripped APK audit.
extern "C" Q_DECL_EXPORT int es_quick_map_application_v1() { return 1; }
#endif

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
  if(args.contains("--host-smoke")) return es::quick::runHostSmoke(app);
  bool const smoke=args.contains("--smoke");
  bool const realSmoke=args.contains("--drape-smoke");
  if(realSmoke && (smoke || !args.contains("--drape"))) return 2;
#ifdef ES_QUICK_ANDROID_MAP_APP
  if(smoke || realSmoke || args.contains("--drape")) return 2;
  // Qt 6.10 returns a typed Context wrapper. Use the QJniObject API explicitly.
  QJniObject const context=QNativeInterface::QAndroidApplication::context();
  if(!context.isValid() ||
      context.callObjectMethod<jstring>("getPackageName").toString()!="org.exploresense.quickmap")
  { qCritical()<<"Unexpected Android application context";return 2; }
  auto const info=context.callObjectMethod("getApplicationInfo","()Landroid/content/pm/ApplicationInfo;");
  auto const cache=context.callObjectMethod("getCacheDir","()Ljava/io/File;");
  if(!info.isValid() || !cache.isValid()) return 2;
  QString const apk=info.getObjectField<jstring>("sourceDir").toString();
  QString const cachePath=cache.callObjectMethod<jstring>("getAbsolutePath").toString();
  if(!QFileInfo(apk).isFile() || !QFileInfo(cachePath).isDir()) return 2;
  QTemporaryDir scratch(QDir(cachePath).filePath("quick-map-XXXXXX"));
  if(!scratch.isValid()) return 2;
  if(!es::quick::prepareAndroidHost(apk.toStdString(),scratch.path().toStdString(),
        std::make_unique<es::quick::QtHostTaskLoop>())) return 2;
  struct AndroidHostGuard { ~AndroidHostGuard() { es::quick::shutdownAndroidHost(); } } host;
  es::quick::selectDrape(apk,scratch.path());
#else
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
#endif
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
          int const idleCopies=map->frameCount();
          QTimer::singleShot(800,&app,[&app,map,verify,idleCopies]{
            if(!verify() || map->frameCount()!=idleCopies)
            { qCritical()<<"Unchanged fixture caused redundant GPU copies";app.exit(7);return; }
            map->zoom(.5,map->width()/2,map->height()/2);
            QTimer::singleShot(800,&app,[&app,map,verify,idleCopies]{
              if(!verify() || map->frameCount()<=idleCopies)
              { qCritical()<<"Changed fixture did not trigger GPU copy";app.exit(8);return; }
              auto tipAt=[map](double x,double y)
              {
                auto * win=map->window();
                QImage const image=win->grabWindow();
                if(image.isNull()) return false;
                auto const p=map->mapToScene(QPointF(x*map->width(),y*map->height()));
                int const px=qRound(p.x()*image.width()/win->width());
                int const py=qRound(p.y()*image.height()/win->height());
                if(!image.rect().contains(px,py)) return false;
                auto const c=image.pixelColor(px,py);
                return c.red()>220 && c.green()<35 && c.blue()>220;
              };
              if(!tipAt(.5,114.0/256.0))
              { qCritical()<<"Initial GPU arrow tip missing";app.exit(9);return; }
              int const beforeRotation=map->frameCount(),commands=map->rotationCommandCount();
              map->rotate(90);
              QTimer::singleShot(800,&app,[&app,map,verify,tipAt,beforeRotation,commands]{
                if(!verify() || map->frameCount()<=beforeRotation ||
                   map->rotationCommandCount()!=commands+1 ||
                   std::abs(map->rotationCommandDegrees()-90)>1e-6 ||
                   !tipAt(142.0/256.0,.5) || tipAt(.5,114.0/256.0))
                { qCritical()<<"GPU marker rotation failed";app.exit(15);return; }
                qInfo()<<"ExploreSense Quick smoke: GPU texture, orientation, layout, recreation, idle-copy suppression and rotation PASS";
                app.exit(0);
              });
            });
          });
        });
      });
    });
    QTimer::singleShot(15000,&app,[&app]{app.exit(5);});
  }
  if(realSmoke)
  {
    auto * map=window->findChild<MapItem *>("map");
    int const outputIndex=args.indexOf("--capture-dir");
    if(!map || outputIndex<0 || outputIndex+1>=args.size()) return 2;
    QString const output=args[outputIndex+1];
    if(!QDir().mkpath(output)) return 2;
    // Screenshot is diagnostic only. Sample the central map region,
    // avoiding UI labels and zoom buttons. Fail for blank/uniform frames.
    auto capture=[window,map,output](QString const & name) -> QImage
    {
      QImage image=window->grabWindow();
      if(image.isNull() || !image.save(QDir(output).filePath(name+".png"))) return {};
      QPointF const a=map->mapToScene(QPointF(.2*map->width(),.2*map->height()));
      QPointF const b=map->mapToScene(QPointF(.8*map->width(),.8*map->height()));
      double const sx=double(image.width())/window->width(),sy=double(image.height())/window->height();
      QRect const region(QPoint(qRound(a.x()*sx),qRound(a.y()*sy)),
                         QPoint(qRound(b.x()*sx),qRound(b.y()*sy)));
      if(!image.rect().contains(region)) return {};
      return image.copy(region).scaled(96,96,Qt::IgnoreAspectRatio,Qt::SmoothTransformation)
          .convertToFormat(QImage::Format_RGB32);
    };
    auto nonuniform=[](QImage const & image)
    {
      if(image.isNull()) return false;
      QSet<QRgb> colors;
      for(int y=0;y<image.height();++y)
        for(int x=0;x<image.width();++x) colors.insert(image.pixel(x,y)&0xfff0f0f0u);
      return colors.size()>=4;
    };
    auto changed=[](QImage const & a,QImage const & b)
    {
      if(a.isNull() || a.size()!=b.size()) return false;
      int different=0;
      for(int y=0;y<a.height();++y) for(int x=0;x<a.width();++x)
      {
        QRgb const p=a.pixel(x,y),q=b.pixel(x,y);
        if(std::abs(qRed(p)-qRed(q))+std::abs(qGreen(p)-qGreen(q))+
           std::abs(qBlue(p)-qBlue(q))>36) ++different;
      }
      return different>a.width()*a.height()/20;
    };
    struct State { QImage first,zoomed;int scale=0,starts=0,frames=0;QPointF center; };
    auto state=std::make_shared<State>();
    QTimer::singleShot(12000,&app,[&,state,capture,nonuniform,changed,map,window]{
      state->first=capture("01-world");
      if(!map->realMapReady() || map->frameCount()<1 || !nonuniform(state->first))
      { qCritical()<<"Real World/WorldCoasts or nonuniform composed map unavailable";app.exit(10);return; }
      state->scale=map->drawScale();
      map->zoom(2,map->width()/2,map->height()/2);
      QTimer::singleShot(8000,&app,[&,state,capture,nonuniform,changed,map,window]{
        state->zoomed=capture("02-zoom");
        if(map->drawScale()<=state->scale || !nonuniform(state->zoomed) ||
            !changed(state->first,state->zoomed))
        { qCritical()<<"Real map zoom did not change viewport and pixels";app.exit(11);return; }
        state->center=map->mapCenter();
        // A drag to the right/down must move the camera west/north.
        // This fixture starts north-up near the center of the world.
        map->pan(map->width()*.15,map->height()*.15);
        QTimer::singleShot(8000,&app,[&,state,capture,nonuniform,changed,map,window]{
          auto panned=capture("03-pan");
          QPointF const center=map->mapCenter();
          qInfo()<<"Drape finger drag right/down: center"<<state->center<<"->"<<center;
          if(center.x()>=state->center.x()-1e-6 ||
             center.y()<=state->center.y()+1e-6 ||
             !nonuniform(panned) || !changed(state->zoomed,panned))
          { qCritical()<<"Real map drag direction or composed pixels incorrect";app.exit(12);return; }
          // Direction assertions moved the center into the Atlantic.
          // Recovery needs a known nonuniform coastal scene, not open water:
          // the earlier passing test recovered around (45,0).
          map->pan(-map->width()*.4,-map->height()*.15);
          QTimer::singleShot(8000,&app,[&,state,capture,nonuniform,map,window]{
          auto coastal=capture("03b-recovery-target");
          QPointF const target=map->mapCenter();
          qInfo()<<"Drape recovery target:"<<target;
          if(std::abs(target.x()-45)>3 || std::abs(target.y())>3 || !nonuniform(coastal))
          { qCritical()<<"Could not establish coastal recovery fixture";app.exit(15);return; }
          state->starts=map->sourceStarts();state->frames=map->frameCount();
          state->center=target;
          state->scale=map->drawScale();
          // Save the previous camera before the resize events reach Drape.
          map->recreateSource();
          window->resize(390,780);
          // Software GL and tile decoding may vary considerably on CI.
          // Require new producer, new copies, registered maps and actual
          // nonuniform pixels together, with a bounded 25-second deadline.
          // Always retain the final screenshot even when an earlier
          // condition is false; log individual conditions to aid diagnosis.
          auto * retry=new QTimer(&app);
          retry->setInterval(1000);
          auto elapsed=std::make_shared<QElapsedTimer>();
          elapsed->start();
          QObject::connect(retry,&QTimer::timeout,&app,[&,state,capture,nonuniform,map,window,retry,elapsed]{
            auto const image=capture("04-recreated");
            bool const starts=map->sourceStarts()>state->starts;
            bool const frames=map->frameCount()>state->frames;
            bool const worlds=map->realMapReady();
            bool const pixels=nonuniform(image);
            bool const compact=window->width()==390 && window->height()==780;
            qInfo()<<"Drape recovery:"<<elapsed->elapsed()<<"ms"
                   <<"starts"<<map->sourceStarts()<<"previous"<<state->starts
                   <<"copies"<<map->frameCount()<<"previous"<<state->frames
                   <<"worlds"<<worlds<<"pixels"<<pixels<<"compact"<<compact
                   <<"center"<<map->mapCenter()<<"previous"<<state->center
                   <<"scale"<<map->drawScale()<<"previous"<<state->scale;
            if(starts && frames && worlds && pixels && compact)
            {
              retry->stop();
              qInfo()<<"Real Drape offline smoke: registered worlds, composed pixels, zoom, pan, recreate PASS";
              app.exit(0);
            }
            else if(elapsed->elapsed()>=25000)
            {
              retry->stop();
              qCritical()<<"Real Drape recreation / compact composition failed";
              app.exit(13);
            }
          });
          retry->start();
          });
        });
      });
    });
    QTimer::singleShot(80000,&app,[&app]{app.exit(14);});
  }
  return app.exec();
}
