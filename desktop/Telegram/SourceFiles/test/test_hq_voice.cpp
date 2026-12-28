#include "ayu/hq_voice_convert.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QTemporaryFile>
#include <QtCore/QtEndian>
#include <algorithm>
#include <cmath>
#include <chrono>
#include <thread>
#include <cstdlib>
#include <iostream>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
}

#define CHECK(...) do { if (!(__VA_ARGS__)) { \
 std::cerr << #__VA_ARGS__ << '\n'; std::abort(); } } while (false)

QByteArray Wav(int rate, int channels, int samples) {
 auto body = QByteArray(samples * channels * 2, '\0');
 for (auto i = 0; i != samples; ++i) {
  const auto amplitude = (i < samples / 2) ? 25000 : 1000;
  const auto value = qint16(std::sin(i * 6.283185307179586 * 440 / rate) * amplitude);
  for (auto channel = 0; channel != channels; ++channel) {
   qToLittleEndian(value, body.data() + (i * channels + channel) * 2);
  }
 }
 auto header = QByteArray("RIFF\0\0\0\0WAVEfmt \x10\0\0\0\x01\0\0\0\0\0\0\0\0\0\0\0\0\0\x10\0data\0\0\0\0", 44);
 qToLittleEndian(quint32(body.size() + 36), header.data() + 4);
 qToLittleEndian(quint16(channels), header.data() + 22);
 qToLittleEndian(quint32(rate), header.data() + 24);
 qToLittleEndian(quint32(rate * channels * 2), header.data() + 28);
 qToLittleEndian(quint16(channels * 2), header.data() + 32);
 qToLittleEndian(quint32(body.size()), header.data() + 40);
 return header + body;
}

int main(int argc, char **argv) {
 const auto app = QCoreApplication(argc, argv);
 auto cancelled = std::atomic<bool>(false);
 const auto input = Wav(44100, 2, 44100 * 2 + 127);
 auto result = Ayu::Voice::Convert({}, input, cancelled);
 CHECK(result.error == Ayu::Voice::Error::None);
 CHECK(result.bytes.startsWith("OggS"));
 CHECK(result.duration >= 2002 && result.duration <= 2004);
 CHECK(result.waveform.size() == 100);
 CHECK(*std::max_element(result.waveform.begin(), result.waveform.begin() + 45)
  > *std::max_element(result.waveform.begin() + 60, result.waveform.end()));
 auto output = QTemporaryFile();
 CHECK(output.open());
 CHECK(output.write(result.bytes) == result.bytes.size());
 CHECK(output.flush());
 auto format = static_cast<AVFormatContext*>(nullptr);
 CHECK(avformat_open_input(&format, output.fileName().toUtf8().constData(), nullptr, nullptr) == 0);
 CHECK(avformat_find_stream_info(format, nullptr) >= 0);
 CHECK(format->nb_streams == 1);
 const auto codec = format->streams[0]->codecpar;
 CHECK(codec->codec_id == AV_CODEC_ID_OPUS);
 CHECK(codec->sample_rate == 48000);
 CHECK(codec->ch_layout.nb_channels == 1);
 avformat_close_input(&format);
 auto file = QTemporaryFile();
 CHECK(file.open());
 CHECK(file.write(Wav(8000, 1, 2000)) > 0);
 CHECK(file.flush());
 CHECK(Ayu::Voice::Convert(file.fileName(), {}, cancelled).duration == 250);
 CHECK(Ayu::Voice::Convert({}, QByteArray("bad audio"), cancelled).error
  == Ayu::Voice::Error::Invalid);
 const auto hour = Wav(8000, 1, 8000 * 3600);
 const auto atLimit = Ayu::Voice::Convert({}, hour, cancelled);
 CHECK(atLimit.error == Ayu::Voice::Error::None);
 CHECK(atLimit.duration == Ayu::Voice::kMaxDuration);
 auto cancelInFlight = std::thread([&] {
  std::this_thread::sleep_for(std::chrono::milliseconds(20));
  cancelled = true;
 });
 const auto interrupted = Ayu::Voice::Convert({}, hour, cancelled);
 cancelInFlight.join();
 CHECK(interrupted.error == Ayu::Voice::Error::Cancelled);
 CHECK(interrupted.bytes.isEmpty());
 cancelled = false;
 const auto longInput = Wav(8000, 1, 8000 * 3601);
 CHECK(Ayu::Voice::Convert({}, longInput, cancelled).error
  == Ayu::Voice::Error::TooLong);
 cancelled = true;
 CHECK(Ayu::Voice::Convert({}, input, cancelled).error
  == Ayu::Voice::Error::Cancelled);
 std::cout << "HQ voice conversion tests passed\n";
}
