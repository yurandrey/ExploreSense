// SPDX-License-Identifier: GPL-3.0-or-later
#include "qt_host_task_loop.hpp"

#include <QCoreApplication>
#include <QDebug>
#include <QThread>
#include <QTimer>
#include <thread>

namespace es::quick
{
int runHostSmoke(QCoreApplication & app)
{
  QtHostTaskLoop loop;
  int calls=0;
  bool owner=true,workerPosted=false;
  auto task=[&] { owner &= QThread::currentThread()==app.thread(); ++calls; };
  base::TaskLoop::Task const copy=task;
  if(!loop.Push(copy).m_isSuccess || calls!=0) return 20;
  std::thread worker([&] { workerPosted=loop.Push(base::TaskLoop::Task(task)).m_isSuccess; });
  worker.join();
  if(!workerPosted || calls!=0) return 21;
  if(loop.Push(base::TaskLoop::Task{}).m_isSuccess) return 22;
  // Queue a sentinel after the first two tasks. FIFO on the same receiver.
  if(!loop.Push([&] {
    if(calls!=2 || !owner) { app.exit(23);return; }
    if(!loop.Push([&] { ++calls; }).m_isSuccess) { app.exit(24);return; }
    loop.Close();
    if(loop.Push(task).m_isSuccess) { app.exit(25);return; }
    QTimer::singleShot(50,&app,[&] {
      if(calls!=2) { app.exit(26);return; }
      qInfo()<<"Qt host smoke: owner thread, queued dispatch, closed rejection and cancellation PASS";
      app.exit(0);
    });
  }).m_isSuccess) return 27;
  QTimer::singleShot(3000,&app,[&] { app.exit(28); });
  return app.exec();
}
}
