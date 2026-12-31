// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "base/task_loop.hpp"

#include <QObject>
#include <atomic>
#include <memory>
#include <mutex>

class QCoreApplication;

namespace es::quick
{
// Construct, close and destroy on the Qt GUI thread. Callers may Push from
// any thread while this object is alive. Join all producers before destruction.
// Accepted queued tasks are discarded if the owner closes before execution.
class QtHostTaskLoop final : public base::TaskLoop
{
public:
  QtHostTaskLoop();
  ~QtHostTaskLoop() override;
  PushResult Push(Task && task) override;
  PushResult Push(Task const & task) override;
  void Close();

private:
  QObject m_receiver;
  std::mutex m_mutex;
  std::shared_ptr<std::atomic<bool>> m_accepting;
};

// Independent host smoke, no map engine or graphics context required.
int runHostSmoke(QCoreApplication & app);
}
