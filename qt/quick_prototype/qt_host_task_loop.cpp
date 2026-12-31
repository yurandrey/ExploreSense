// SPDX-License-Identifier: GPL-3.0-or-later
#include "qt_host_task_loop.hpp"

#include <QCoreApplication>
#include <QEvent>
#include <QMetaObject>
#include <QThread>
#include <utility>

namespace es::quick
{
QtHostTaskLoop::QtHostTaskLoop()
  : m_accepting(std::make_shared<std::atomic<bool>>(true))
{
  if (!QCoreApplication::instance() ||
      QThread::currentThread() != QCoreApplication::instance()->thread())
    qFatal("QtHostTaskLoop must be constructed on the Qt application thread");
}

QtHostTaskLoop::~QtHostTaskLoop() { Close(); }

base::TaskLoop::PushResult QtHostTaskLoop::Push(Task && task)
{
  std::lock_guard lock(m_mutex);
  if (!task || !m_accepting->load(std::memory_order_acquire))
    return {};
  auto state=m_accepting;
  // Even GUI-originated work is queued: avoid unexpected reentrancy.
  bool const posted=QMetaObject::invokeMethod(&m_receiver,
      [state, task=std::move(task)]() mutable
      {
        if (state->load(std::memory_order_acquire)) task();
      }, Qt::QueuedConnection);
  return {posted,kNoId};
}

base::TaskLoop::PushResult QtHostTaskLoop::Push(Task const & task)
{
  return Push(Task(task));
}

void QtHostTaskLoop::Close()
{
  if (QThread::currentThread()!=m_receiver.thread())
    qFatal("QtHostTaskLoop must be closed on its owner thread");
  {
    std::lock_guard lock(m_mutex);
    m_accepting->store(false,std::memory_order_release);
  }
  // No new posts can pass the gate after the lock above. Only this private
  // receiver is affected; the rest of Qt's event queue is left untouched.
  QCoreApplication::removePostedEvents(&m_receiver,QEvent::MetaCall);
}
}
