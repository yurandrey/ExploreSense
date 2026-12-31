// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "base/task_loop.hpp"
#include <memory>
#include <string>
namespace es::quick
{
// Configure before Framework; destroy Framework owners and join workers before shutdown.
bool prepareAndroidHost(std::string const & apk,std::string const & scratch,
                        std::unique_ptr<base::TaskLoop> gui);
void shutdownAndroidHost();
}
