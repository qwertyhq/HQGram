#include "ayu/hq_voice_convert.h"

#include <QtCore/QBuffer>
#include <QtCore/QFile>
#include <QtCore/qscopeguard.h>
#include <algorithm>
#include <cmath>
#include <memory>
#include <numeric>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>
}

namespace Ayu::Voice {
namespace {

constexpr auto kWaveformBins = 100;
constexpr auto kPeakSamples = kFrequency / 100;

int Read(void *opaque, uint8_t *buffer, int size) {
	const auto result = static_cast<QIODevice*>(opaque)->read(
		reinterpret_cast<char*>(buffer),
		size);
	return (result < 0) ? AVERROR(EIO) : result ? int(result) : AVERROR_EOF;
}

int Write(void *opaque, const uint8_t *buffer, int size) {
	const auto result = static_cast<QIODevice*>(opaque)->write(
		reinterpret_cast<const char*>(buffer),
		size);
	return (result < 0) ? AVERROR(EIO) : int(result);
}

int64_t Seek(void *opaque, int64_t offset, int whence) {
	const auto device = static_cast<QIODevice*>(opaque);
	if (whence == AVSEEK_SIZE) {
		return device->size();
	}
	const auto position = (whence == SEEK_SET) ? offset
		: (whence == SEEK_CUR) ? device->pos() + offset
		: (whence == SEEK_END) ? device->size() + offset
		: qint64(-1);
	return (position >= 0 && device->seek(position)) ? position : -1;
}

QVector<signed char> Waveform(const QVector<float> &peaks) {
	auto result = QVector<signed char>();
	if (peaks.empty()) {
		return result;
	}
	auto bins = QVector<float>(kWaveformBins);
	for (auto i = qsizetype(0); i != peaks.size(); ++i) {
		const auto bin = int(i * kWaveformBins / peaks.size());
		bins[bin] = std::max(bins[bin], peaks[i]);
	}
	const auto average = std::accumulate(bins.begin(), bins.end(), 0.)
		/ kWaveformBins;
	const auto scale = std::max(average * 1.8, 2500. / 32768.);
	result.reserve(kWaveformBins);
	for (const auto peak : bins) {
		result.push_back(static_cast<signed char>(
			std::clamp(int(peak * 31 / scale), 0, 31)));
	}
	return result;
}

Result Run(
		QIODevice &device,
		const std::atomic<bool> &cancelled) {
	auto inputIo = avio_alloc_context(
		static_cast<unsigned char*>(av_malloc(4096)),
		4096,
		0,
		&device,
		&Read,
		nullptr,
		&Seek);
	if (!inputIo) {
		return {};
	}
	const auto inputIoGuard = qScopeGuard([&] {
		av_freep(&inputIo->buffer);
		avio_context_free(&inputIo);
	});
	auto input = avformat_alloc_context();
	if (!input) {
		return {};
	}
	const auto inputGuard = qScopeGuard([&] { avformat_close_input(&input); });
	input->pb = inputIo;
	input->flags |= AVFMT_FLAG_CUSTOM_IO;
	av_opt_set(input, "protocol_whitelist", "", 0);
	input->io_open = [](AVFormatContext*, AVIOContext**, const char*, int,
			AVDictionary**) { return AVERROR(EPERM); };
	input->interrupt_callback.callback = [](void *opaque) {
		return static_cast<const std::atomic<bool>*>(opaque)->load() ? 1 : 0;
	};
	input->interrupt_callback.opaque = const_cast<std::atomic<bool>*>(&cancelled);
	if (avformat_open_input(&input, nullptr, nullptr, nullptr) < 0
		|| avformat_find_stream_info(input, nullptr) < 0) {
		return {};
	}
	const auto streamId = av_find_best_stream(
		input,
		AVMEDIA_TYPE_AUDIO,
		-1,
		-1,
		nullptr,
		0);
	if (streamId < 0) {
		return {};
	}
	const auto stream = input->streams[streamId];
	if (stream->duration != AV_NOPTS_VALUE
		&& av_rescale_q(stream->duration, stream->time_base, { 1, 1000 })
			> kMaxDuration) {
		return { .error = Error::TooLong };
	}
	const auto decoderCodec = avcodec_find_decoder(stream->codecpar->codec_id);
	auto decoder = avcodec_alloc_context3(decoderCodec);
	const auto decoderGuard = qScopeGuard([&] { avcodec_free_context(&decoder); });
	if (!decoderCodec || !decoder
		|| avcodec_parameters_to_context(decoder, stream->codecpar) < 0) {
		return {};
	}
	decoder->thread_count = 1;
	if (avcodec_open2(decoder, decoderCodec, nullptr) < 0) {
		return {};
	}
	const auto codec = avcodec_find_encoder(AV_CODEC_ID_OPUS);
	auto encoder = avcodec_alloc_context3(codec);
	const auto encoderGuard = qScopeGuard([&] { avcodec_free_context(&encoder); });
	if (!codec || !encoder) {
		return {};
	}
	auto supported = static_cast<const void*>(nullptr);
	if (avcodec_get_supported_config(
			nullptr,
			codec,
			AV_CODEC_CONFIG_SAMPLE_FORMAT,
			0,
			&supported,
			nullptr) < 0 || !supported) {
		return {};
	}
	const auto formats = static_cast<const AVSampleFormat*>(supported);
	encoder->sample_fmt = formats[0];
	if (encoder->sample_fmt != AV_SAMPLE_FMT_FLT
		&& encoder->sample_fmt != AV_SAMPLE_FMT_FLTP) {
		for (auto format = formats; *format != AV_SAMPLE_FMT_NONE; ++format) {
			if (*format == AV_SAMPLE_FMT_FLT || *format == AV_SAMPLE_FMT_FLTP) {
				encoder->sample_fmt = *format;
				break;
			}
		}
	}
	if (encoder->sample_fmt != AV_SAMPLE_FMT_FLT
		&& encoder->sample_fmt != AV_SAMPLE_FMT_FLTP) {
		return {};
	}
	encoder->ch_layout = AV_CHANNEL_LAYOUT_MONO;
	encoder->sample_rate = kFrequency;
	encoder->time_base = { 1, kFrequency };
	encoder->bit_rate = 32000;
	encoder->thread_count = 1;
	encoder->strict_std_compliance = FF_COMPLIANCE_EXPERIMENTAL;
	encoder->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
	if (avcodec_open2(encoder, codec, nullptr) < 0) {
		return {};
	}
	auto outputBytes = QByteArray();
	auto outputDevice = QBuffer(&outputBytes);
	if (!outputDevice.open(QIODevice::ReadWrite)) {
		return {};
	}
	auto outputIo = avio_alloc_context(
		static_cast<unsigned char*>(av_malloc(4096)),
		4096,
		1,
		&outputDevice,
		nullptr,
		&Write,
		&Seek);
	if (!outputIo) {
		return {};
	}
	const auto outputIoGuard = qScopeGuard([&] {
		av_freep(&outputIo->buffer);
		avio_context_free(&outputIo);
	});
	auto output = static_cast<AVFormatContext*>(nullptr);
	if (avformat_alloc_output_context2(&output, nullptr, "opus", nullptr) < 0) {
		return {};
	}
	const auto outputGuard = qScopeGuard([&] { avformat_free_context(output); });
	output->pb = outputIo;
	output->flags |= AVFMT_FLAG_CUSTOM_IO;
	const auto destination = avformat_new_stream(output, nullptr);
	if (!destination
		|| avcodec_parameters_from_context(destination->codecpar, encoder) < 0) {
		return {};
	}
	destination->time_base = encoder->time_base;
	if (avformat_write_header(output, nullptr) < 0) {
		return {};
	}
	auto resampler = static_cast<SwrContext*>(nullptr);
	auto sourceLayout = AVChannelLayout();
	auto sourceFormat = AV_SAMPLE_FMT_NONE;
	auto sourceRate = 0;
	const auto layoutGuard = qScopeGuard([&] {
		av_channel_layout_uninit(&sourceLayout);
	});
	const auto resamplerGuard = qScopeGuard([&] { swr_free(&resampler); });
	auto decoded = av_frame_alloc();
	auto encoded = av_frame_alloc();
	auto packet = av_packet_alloc();
	auto outgoing = av_packet_alloc();
	const auto framesGuard = qScopeGuard([&] {
		av_frame_free(&decoded);
		av_frame_free(&encoded);
		av_packet_free(&packet);
		av_packet_free(&outgoing);
	});
	if (!decoded || !encoded || !packet || !outgoing) {
		return {};
	}
	auto pending = QByteArray();
	auto converted = QVector<float>();
	auto peaks = QVector<float>();
	auto peak = float(0);
	auto peakCount = 0;
	auto samples = qint64(0);
	auto written = qint64(0);
	auto tooLong = false;
	const auto receive = [&] {
		while (!cancelled.load()) {
			const auto status = avcodec_receive_packet(encoder, outgoing);
			if (status == AVERROR(EAGAIN) || status == AVERROR_EOF) {
				return true;
			} else if (status < 0) {
				return false;
			}
			av_packet_rescale_ts(outgoing, encoder->time_base, destination->time_base);
			outgoing->stream_index = destination->index;
			const auto sent = av_interleaved_write_frame(output, outgoing);
			av_packet_unref(outgoing);
			if (sent < 0) {
				return false;
			}
		}
		return false;
	};
	const auto encode = [&](bool flush) {
		const auto frameSamples = encoder->frame_size ? encoder->frame_size : 960;
		while (pending.size() >= frameSamples * int(sizeof(float))
			|| (flush && !pending.isEmpty())) {
			if (cancelled.load()) {
				return false;
			}
			av_frame_unref(encoded);
			encoded->format = encoder->sample_fmt;
			encoded->sample_rate = kFrequency;
			encoded->nb_samples = int(std::min(
				qsizetype(frameSamples),
				pending.size() / qsizetype(sizeof(float))));
			encoded->pts = written;
			if (av_channel_layout_copy(&encoded->ch_layout, &encoder->ch_layout) < 0
				|| av_frame_get_buffer(encoded, 0) < 0) {
				return false;
			}
			const auto bytes = encoded->nb_samples * int(sizeof(float));
			memcpy(encoded->data[0], pending.constData(), bytes);
			pending.remove(0, bytes);
			written += encoded->nb_samples;
			if (avcodec_send_frame(encoder, encoded) < 0 || !receive()) {
				return false;
			}
		}
		return true;
	};
	const auto resample = [&](AVFrame *frame) {
		if (resampler && frame
			&& (sourceRate != frame->sample_rate
				|| sourceFormat != frame->format
				|| av_channel_layout_compare(&sourceLayout, &frame->ch_layout))) {
			// The rest of the file has another format: start the resampler anew.
			swr_free(&resampler);
			av_channel_layout_uninit(&sourceLayout);
		}
		if (!resampler) {
			if (!frame || frame->sample_rate <= 0
				|| swr_alloc_set_opts2(
					&resampler,
					&encoder->ch_layout,
					encoder->sample_fmt,
					kFrequency,
					&frame->ch_layout,
					AVSampleFormat(frame->format),
					frame->sample_rate,
					0,
					nullptr) < 0
				|| swr_init(resampler) < 0
				|| av_channel_layout_copy(&sourceLayout, &frame->ch_layout) < 0) {
				return false;
			}
			sourceRate = frame->sample_rate;
			sourceFormat = AVSampleFormat(frame->format);
		}
		const auto capacity = swr_get_out_samples(
			resampler,
			frame ? frame->nb_samples : 0);
		if (capacity < 0) {
			return false;
		}
		converted.resize(capacity);
		auto target = reinterpret_cast<uint8_t*>(converted.data());
		const auto count = swr_convert(
			resampler,
			&target,
			capacity,
			frame ? const_cast<const uint8_t**>(frame->extended_data) : nullptr,
			frame ? frame->nb_samples : 0);
		if (count < 0) {
			return false;
		}
		samples += count;
		if (samples > kMaxDuration * kFrequency / 1000) {
			tooLong = true;
			return false;
		}
		for (auto i = 0; i != count; ++i) {
			if (!std::isfinite(converted[i])) {
				return false;
			}
			peak = std::max(peak, std::abs(converted[i]));
			if (++peakCount == kPeakSamples) {
				peaks.push_back(peak);
				peak = 0;
				peakCount = 0;
			}
		}
		pending.append(reinterpret_cast<const char*>(converted.constData()),
			count * int(sizeof(float)));
		return encode(false);
	};
	const auto drain = [&] {
		while (!cancelled.load()) {
			const auto status = avcodec_receive_frame(decoder, decoded);
			if (status == AVERROR(EAGAIN) || status == AVERROR_EOF) {
				return true;
			} else if (status == AVERROR_INVALIDDATA) {
				continue;
			} else if (status < 0 || !resample(decoded)) {
				return false;
			}
			av_frame_unref(decoded);
		}
		return false;
	};
	auto read = 0;
	while (!cancelled.load() && (read = av_read_frame(input, packet)) >= 0) {
		const auto relevant = packet->stream_index == streamId;
		const auto status = relevant ? avcodec_send_packet(decoder, packet) : 0;
		av_packet_unref(packet);
		if (status == AVERROR_INVALIDDATA) {
			// Players skip a damaged piece as well.
			continue;
		} else if (status < 0 || (relevant && !drain())) {
			return { .error = tooLong ? Error::TooLong : Error::Invalid };
		}
	}
	if (cancelled.load()) {
		return { .error = Error::Cancelled };
	}
	if (read != AVERROR_EOF || avcodec_send_packet(decoder, nullptr) < 0
		|| !drain()) {
		return { .error = tooLong ? Error::TooLong : Error::Invalid };
	}
	if (!resample(nullptr) || !samples || !encode(true)
		|| avcodec_send_frame(encoder, nullptr) < 0 || !receive()
		|| av_write_trailer(output) < 0) {
		return { .error = tooLong ? Error::TooLong : Error::Invalid };
	}
	if (peakCount) {
		peaks.push_back(peak);
	}
	avio_flush(outputIo);
	return {
		.bytes = std::move(outputBytes),
		.waveform = Waveform(peaks),
		.duration = (samples * 1000 + kFrequency - 1) / kFrequency,
		.error = Error::None,
	};
}

} // namespace

Result Convert(
		const QString &path,
		const QByteArray &content,
		const std::atomic<bool> &cancelled) {
	if (cancelled.load()) {
		return { .error = Error::Cancelled };
	}
	auto device = std::unique_ptr<QIODevice>();
	if (!content.isEmpty()) {
		auto buffer = std::make_unique<QBuffer>();
		buffer->setData(content);
		device = std::move(buffer);
	} else {
		device = std::make_unique<QFile>(path);
	}
	if (!device->open(QIODevice::ReadOnly)) {
		return {};
	}
	auto result = Run(*device, cancelled);
	if (cancelled.load()) {
		return { .error = Error::Cancelled };
	}
	return result;
}

} // namespace Ayu::Voice
