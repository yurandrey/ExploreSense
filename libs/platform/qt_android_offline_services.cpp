// SPDX-License-Identifier: GPL-3.0-or-later
// Only built for the isolated Qt Android native link probe.
// No production workspace, Java SDK or network services in this target.
#include "platform/platform.hpp"
#include "platform/qt_android_host.hpp"
#include "base/file_name_utils.hpp"
#include "platform/http_client.hpp"
#include "platform/http_request.hpp"
#include "platform/http_thread_callback.hpp"
#include "platform/http_uploader.hpp"
#include "platform/http_uploader_background.hpp"
#include "platform/locale.hpp"
#include "platform/network_policy.hpp"
#include "platform/socket.hpp"
#include "base/logging.hpp"

#include <QCoreApplication>
#include <QLocale>
#include <QThread>
#include <QTimer>
#include <QObject>

namespace
{
class QtOfflinePlatform final : public Platform
{
public:
  bool Prepare(std::string const & apk,std::string const & scratch,std::unique_ptr<base::TaskLoop> gui)
  {
    if(m_prepared || !gui || apk.empty() || scratch.empty() ||
        !QCoreApplication::instance() ||
        QThread::currentThread()!=QCoreApplication::instance()->thread()) return false;
    auto const path=base::AddSlashIfNeeded(scratch);
    ConfigureAndroidHost(apk,path,path,false,std::move(gui));
    SetSettingsDir(path);
    m_prepared=true;
    return true;
  }
  void Shutdown() { SetGuiThread(nullptr); }
private:
  bool m_prepared=false;
};
QtOfflinePlatform & offlinePlatform()
{
  static QtOfflinePlatform platform;
  return platform;
}
}
Platform & GetPlatform() { return offlinePlatform(); }
namespace es::quick
{
bool prepareAndroidHost(std::string const & apk,std::string const & scratch,
                        std::unique_ptr<base::TaskLoop> gui)
{ return offlinePlatform().Prepare(apk,scratch,std::move(gui)); }
void shutdownAndroidHost() { offlinePlatform().Shutdown(); }
}

std::string Platform::DeviceName() const { return "Android Qt link probe"; }
std::string Platform::DeviceModel() const { return {}; }
std::string Platform::Version() const { return "0.0-link-probe"; }
int32_t Platform::IntVersion() const { return 0; }
std::string Platform::GetMemoryInfo() const { return {}; }
Platform::EConnectionType Platform::ConnectionStatus() { return EConnectionType::CONNECTION_NONE; }
Platform::ChargingStatus Platform::GetChargingStatus() { return ChargingStatus::Unknown; }
uint8_t Platform::GetBatteryLevel() { return 100; } // Existing API unknown sentinel.

std::vector<std::string> GetAndroidSystemLanguages()
{
  std::vector<std::string> result;
  for (auto const & language : QLocale::system().uiLanguages())
    result.push_back(language.toStdString());
  if (result.empty()) result.emplace_back("en");
  return result;
}

namespace platform
{
namespace
{
Locale fromQtLocale(QLocale const & locale)
{
  auto const parts=locale.name().split('_');
  return {parts.value(0).toStdString(),parts.value(1).toStdString(),
          locale.currencySymbol(QLocale::CurrencyIsoCode).toStdString(),
          locale.decimalPoint().toStdString(),locale.groupSeparator().toStdString()};
}
}
Locale GetCurrentLocale() { return fromQtLocale(QLocale::system()); }
bool GetLocale(std::string name,Locale & result)
{
  QLocale const locale(QString::fromStdString(name));
  if (locale.language()==QLocale::C && name!="C") return false;
  result=fromQtLocale(locale);
  return true;
}

NetworkPolicy GetCurrentNetworkPolicy() { return NetworkPolicy(false); }
bool HttpClient::RunHttpRequest()
{
  m_errorCode=downloader::non_http_error_code::kCancelled;
  m_urlReceived.clear();
  m_serverResponse.clear();
  return false;
}
HttpUploader::Result HttpUploader::Upload() const { return {-6,"Offline Qt link probe"}; }
void HttpUploaderBackground::Upload() const { LOG(LWARNING, ("Offline Qt link probe: upload denied")); }
std::unique_ptr<Socket> CreateSocket() { return std::make_unique<StubSocket>(); }

void SecureStorage::Save(std::string const &,std::string const &)
{ LOG(LWARNING, ("Secure storage unavailable in Qt link probe")); }
bool SecureStorage::Load(std::string const &,std::string & value)
{ value.clear();return false; }
void SecureStorage::Remove(std::string const &)
{ LOG(LWARNING, ("Secure storage unavailable in Qt link probe")); }
}

// Existing downloader contract requires asynchronous completion on the
// owning GUI thread, not an inline callback from the request constructor.
// The context object cancels delivery if the request is destroyed.
class HttpThread final : public QObject
{
public:
  HttpThread(downloader::IHttpThreadCallback & cb,int64_t beg,int64_t end)
  {
    if (!QCoreApplication::instance() ||
        QThread::currentThread()!=QCoreApplication::instance()->thread())
      qFatal("Offline Qt link probe downloader requires GUI owner");
    QTimer::singleShot(0,this,[&cb,beg,end] {
      cb.OnFinish(downloader::non_http_error_code::kCancelled,beg,end);
      // The callback may delete this request. Never access it again.
    });
  }
};
namespace downloader
{
HttpThread * CreateNativeHttpThread(std::string const &,IHttpThreadCallback & cb,
                                    int64_t beg,int64_t end,int64_t,std::string const &)
{ return new HttpThread(cb,beg,end); }
void DeleteNativeHttpThread(HttpThread * request) { delete request; }
}
