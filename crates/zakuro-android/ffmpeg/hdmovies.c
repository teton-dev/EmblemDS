/*
 * libexalt_ffmpeg.so: what ExaltDS's HD movie import (crates/zakuro-android/src/hd_import.rs) needs of FFmpeg,
 * behind a few plain C calls, so that the Rust side loads it with dlopen and needs no FFmpeg structures:
 * a video file's size, rate and length, and its pictures from a time on, through a filter chain (deinterlacing,
 * cropping, scaling) as RGB24 or NV12. The file is given as a descriptor the caller keeps open, never a path.
 *
 * FFmpeg (https://ffmpeg.org) is LGPL-2.1-or-later and is linked dynamically: libavformat, libavcodec,
 * libavfilter, libswscale and libavutil ship beside this library, built from unmodified source by
 * android/scripts/build-ffmpeg.sh. This file is part of zakuro-android (MIT).
 */
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include <libavcodec/avcodec.h>
#include <libavfilter/avfilter.h>
#include <libavfilter/buffersink.h>
#include <libavfilter/buffersrc.h>
#include <libavformat/avformat.h>
#include <libavutil/opt.h>

#define EXPORT __attribute__((visibility("default")))

typedef struct Video {
    AVFormatContext *format;
    AVCodecContext *codec;
    AVFilterGraph *graph;
    AVFilterContext *source, *sink;
    AVPacket *packet;
    AVFrame *decoded, *filtered;
    int stream, width, height, nv12, ended, flushed;
    int64_t count; /* pictures out of the filters, which time those without a timestamp (raw H.264) */
    int64_t decoded_count; /* and out of the decoder, the same before the filters, which drop untimed pictures */
    double start, half;
    double idet[3]; /* an idet filter's running totals so far: top first, bottom first and progressive pictures */
} Video;

static void say(char *error, int length, const char *what, int code) {
    char text[128] = "";
    if (code < 0) av_strerror(code, text, sizeof text);
    if (error && length > 0) snprintf(error, (size_t)length, "%s%s%s", what, code < 0 ? ": " : "", text);
}

/*
 * The file, read through a descriptor at a position of each open's own. A video the player picked is reached only
 * through the picker's descriptor: reopening it by a path (/proc/self/fd/N) is refused for a file that is another
 * app's or a cloud provider's (the likely cause of GitHub #4). The import opens one file many times, so each open
 * reads with pread and never moves the descriptor's shared offset.
 */
typedef struct Source { int fd; int64_t at, size; } Source;

static int source_read(void *opaque, uint8_t *buffer, int size) {
    Source *s = opaque;
    ssize_t n;
    do n = pread(s->fd, buffer, (size_t)size, s->at); while (n < 0 && errno == EINTR);
    if (n < 0) return AVERROR(errno);
    if (n == 0) return AVERROR_EOF;
    s->at += n;
    return (int)n;
}

static int64_t source_seek(void *opaque, int64_t offset, int whence) {
    Source *s = opaque;
    switch (whence & ~AVSEEK_FORCE) {
    case AVSEEK_SIZE: return s->size;
    case SEEK_SET: break;
    case SEEK_CUR: offset += s->at; break;
    case SEEK_END: offset += s->size; break;
    default: return AVERROR(EINVAL);
    }
    if (offset < 0) return AVERROR(EINVAL);
    return s->at = offset;
}

static void free_source(AVIOContext **io) {
    if (!*io) return;
    av_freep(&(*io)->opaque);
    av_freep(&(*io)->buffer);
    avio_context_free(io);
}

/* closes what open_input opened: FFmpeg leaves a context's own reader to whoever gave it one. */
static void close_input(AVFormatContext **format) {
    AVIOContext *io = *format ? (*format)->pb : NULL;
    avformat_close_input(format);
    free_source(&io);
}

static int open_input(int fd, AVFormatContext **format, int *stream, char *error, int length) {
    struct stat st;
    if (fd < 0 || fstat(fd, &st) != 0) { int code = AVERROR(fd < 0 ? EBADF : errno); say(error, length, "can't open the file", code); return code; }
    /* the import seeks all through the video: a stream (a pipe from some providers) can't be read that way */
    if (!S_ISREG(st.st_mode)) {
        say(error, length, "the file can only be streamed from where it is; copy it to this device and choose the copy", 0);
        return AVERROR(ESPIPE);
    }
    enum { BUFFER = 1 << 16 };
    Source *source = av_malloc(sizeof *source);
    uint8_t *buffer = av_malloc(BUFFER);
    AVIOContext *io = source && buffer ? avio_alloc_context(buffer, BUFFER, 0, source, source_read, NULL, source_seek) : NULL;
    if (!io) { av_free(source); av_free(buffer); say(error, length, "can't open the file", AVERROR(ENOMEM)); return AVERROR(ENOMEM); }
    *source = (Source){ .fd = fd, .at = 0, .size = st.st_size };
    if (!(*format = avformat_alloc_context())) { free_source(&io); say(error, length, "can't open the file", AVERROR(ENOMEM)); return AVERROR(ENOMEM); }
    (*format)->pb = io;
    int code = avformat_open_input(format, NULL, NULL, NULL);
    if (code < 0) { free_source(&io); say(error, length, "can't open the file", code); return code; }
    code = avformat_find_stream_info(*format, NULL);
    if (code < 0) { say(error, length, "can't read the file's streams", code); return code; }
    *stream = av_find_best_stream(*format, AVMEDIA_TYPE_VIDEO, -1, -1, NULL, 0);
    if (*stream < 0) { say(error, length, "the file has no video", *stream); return *stream; }
    return 0;
}

/* size, pictures a second, whether interlaced, and length in seconds. 0 when read. */
EXPORT int hd_info(int fd, int *width, int *height, double *fps, int *interlaced, double *seconds, char *error, int length) {
    AVFormatContext *format = NULL;
    int stream = -1, code = open_input(fd, &format, &stream, error, length);
    if (code >= 0) {
        AVStream *s = format->streams[stream];
        *width = s->codecpar->width;
        *height = s->codecpar->height;
        AVRational rate = s->avg_frame_rate.num ? s->avg_frame_rate : s->r_frame_rate;
        *fps = rate.den ? av_q2d(rate) : 0;
        enum AVFieldOrder order = s->codecpar->field_order;
        *interlaced = order == AV_FIELD_TT || order == AV_FIELD_BB || order == AV_FIELD_TB || order == AV_FIELD_BT;
        *seconds = format->duration > 0 ? format->duration / (double)AV_TIME_BASE : 0;
    }
    close_input(&format);
    return code < 0 ? code : 0;
}

EXPORT void hd_close(Video *v) {
    if (!v) return;
    avfilter_graph_free(&v->graph);
    av_frame_free(&v->decoded);
    av_frame_free(&v->filtered);
    av_packet_free(&v->packet);
    avcodec_free_context(&v->codec);
    close_input(&v->format);
    free(v);
}

/* the file's pictures from start seconds on, through filters ("" for none, else an FFmpeg filter chain that ends
 * at width x height), as RGB24 or, with nv12, NV12. none when it can't, and why in error. */
EXPORT Video *hd_open(int fd, double start, const char *filters, int width, int height, int nv12, char *error, int length) {
    Video *v = calloc(1, sizeof *v);
    if (!v) return NULL;
    v->width = width, v->height = height, v->nv12 = nv12, v->start = start;
    int code = open_input(fd, &v->format, &v->stream, error, length);
    if (code < 0) { hd_close(v); return NULL; }
    AVStream *s = v->format->streams[v->stream];
    const AVCodec *decoder = avcodec_find_decoder(s->codecpar->codec_id);
    if (!decoder) { say(error, length, "this build can't decode the file's video", 0); hd_close(v); return NULL; }
    v->codec = avcodec_alloc_context3(decoder);
    avcodec_parameters_to_context(v->codec, s->codecpar);
    v->codec->thread_count = 0;
    v->codec->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
    v->codec->pkt_timebase = s->time_base;
    if ((code = avcodec_open2(v->codec, decoder, NULL)) < 0) { say(error, length, "can't start the decoder", code); hd_close(v); return NULL; }
    AVRational rate = s->avg_frame_rate.num ? s->avg_frame_rate : s->r_frame_rate;
    v->half = rate.num ? 0.5 * av_q2d(av_inv_q(rate)) : 0.001;
    if (start > 0) {
        int64_t at = (int64_t)(start / av_q2d(s->time_base));
        if (s->start_time != AV_NOPTS_VALUE) at += s->start_time;
        av_seek_frame(v->format, v->stream, at, AVSEEK_FLAG_BACKWARD);
    }
    /* buffer -> filters -> format -> sink */
    v->graph = avfilter_graph_alloc();
    char args[256];
    AVRational tb = s->time_base, sar = s->codecpar->sample_aspect_ratio.num ? s->codecpar->sample_aspect_ratio : (AVRational){1, 1};
    snprintf(args, sizeof args, "video_size=%dx%d:pix_fmt=%d:time_base=%d/%d:pixel_aspect=%d/%d", v->codec->width, v->codec->height,
             v->codec->pix_fmt, tb.num, tb.den, sar.num, sar.den);
    if ((code = avfilter_graph_create_filter(&v->source, avfilter_get_by_name("buffer"), "in", args, NULL, v->graph)) < 0 ||
        (code = avfilter_graph_create_filter(&v->sink, avfilter_get_by_name("buffersink"), "out", NULL, NULL, v->graph)) < 0) {
        say(error, length, "can't make the filters", code); hd_close(v); return NULL;
    }
    char chain[1024];
    snprintf(chain, sizeof chain, "%s%sformat=%s", filters, filters[0] ? "," : "", nv12 ? "nv12" : "rgb24");
    AVFilterInOut *outputs = avfilter_inout_alloc(), *inputs = avfilter_inout_alloc();
    outputs->name = av_strdup("in"), outputs->filter_ctx = v->source, outputs->pad_idx = 0, outputs->next = NULL;
    inputs->name = av_strdup("out"), inputs->filter_ctx = v->sink, inputs->pad_idx = 0, inputs->next = NULL;
    code = avfilter_graph_parse_ptr(v->graph, chain, &inputs, &outputs, NULL);
    avfilter_inout_free(&inputs);
    avfilter_inout_free(&outputs);
    if (code < 0 || (code = avfilter_graph_config(v->graph, NULL)) < 0) { say(error, length, "the filters don't fit", code); hd_close(v); return NULL; }
    v->packet = av_packet_alloc();
    v->decoded = av_frame_alloc();
    v->filtered = av_frame_alloc();
    return v;
}

/* copies a filtered picture out, row by row, the planes one after the other. */
static void copy_out(Video *v, uint8_t *out) {
    AVFrame *f = v->filtered;
    if (!v->nv12) {
        for (int y = 0; y < v->height; y++) memcpy(out + (size_t)y * v->width * 3, f->data[0] + (size_t)y * f->linesize[0], (size_t)v->width * 3);
        return;
    }
    for (int y = 0; y < v->height; y++) memcpy(out + (size_t)y * v->width, f->data[0] + (size_t)y * f->linesize[0], (size_t)v->width);
    uint8_t *uv = out + (size_t)v->width * v->height;
    for (int y = 0; y < v->height / 2; y++) memcpy(uv + (size_t)y * v->width, f->data[1] + (size_t)y * f->linesize[1], (size_t)v->width);
}

/* idet's multi-frame totals, when the chain has it: they ride on each picture's metadata ("123.00"), each the
 * count so far, so the last picture's are the whole run's. */
static void keep_idet(Video *v) {
    static const char *const keys[3] = {"lavfi.idet.multiple.tff", "lavfi.idet.multiple.bff", "lavfi.idet.multiple.progressive"};
    for (int i = 0; i < 3; i++) {
        AVDictionaryEntry *e = av_dict_get(v->filtered->metadata, keys[i], NULL, 0);
        if (e) v->idet[i] = strtod(e->value, NULL);
    }
}

/* the next picture into out (width*height*3 bytes RGB, or width*height*3/2 NV12) and its time in seconds:
 * 1 when there is one, 0 at the end, negative on an error. pictures before the start are dropped. */
EXPORT int hd_next(Video *v, uint8_t *out, double *seconds) {
    AVRational tb = av_buffersink_get_time_base(v->sink);
    for (;;) {
        int code = av_buffersink_get_frame(v->sink, v->filtered);
        if (code >= 0) {
            AVStream *s = v->format->streams[v->stream];
            double at;
            if (v->filtered->pts == AV_NOPTS_VALUE) {
                at = v->count * 2 * v->half;
            } else {
                at = v->filtered->pts * av_q2d(tb);
                if (s->start_time != AV_NOPTS_VALUE) at -= s->start_time * av_q2d(s->time_base);
            }
            v->count++;
            if (v->filtered->width != v->width || v->filtered->height != v->height) {
                av_frame_unref(v->filtered);
                return AVERROR(EINVAL);
            }
            if (at + v->half < v->start) { av_frame_unref(v->filtered); continue; }
            keep_idet(v);
            copy_out(v, out);
            *seconds = at;
            av_frame_unref(v->filtered);
            return 1;
        }
        if (code == AVERROR_EOF) return 0;
        if (code != AVERROR(EAGAIN)) return code;
        /* the filters want a picture: decode one */
        code = avcodec_receive_frame(v->codec, v->decoded);
        if (code >= 0) {
            v->decoded->pts = v->decoded->best_effort_timestamp;
            if (v->decoded->pts == AV_NOPTS_VALUE) {
                AVRational tb = v->format->streams[v->stream]->time_base;
                v->decoded->pts = (int64_t)(v->decoded_count * 2 * v->half / av_q2d(tb) + 0.5);
            }
            v->decoded_count++;
            code = av_buffersrc_add_frame_flags(v->source, v->decoded, AV_BUFFERSRC_FLAG_KEEP_REF);
            av_frame_unref(v->decoded);
            if (code < 0) return code;
            continue;
        }
        if (code == AVERROR_EOF) {
            if (!v->flushed) {
                v->flushed = 1;
                if ((code = av_buffersrc_add_frame(v->source, NULL)) < 0) return code;
                continue;
            }
            return 0;
        }
        if (code != AVERROR(EAGAIN)) return code;
        /* the decoder wants a packet; at the file's end it is told so once, drains, then says EOF */
        if (v->ended) return 0;
        code = av_read_frame(v->format, v->packet);
        if (code < 0) {
            v->ended = 1;
            avcodec_send_packet(v->codec, NULL);
            continue;
        }
        if (v->packet->stream_index == v->stream) avcodec_send_packet(v->codec, v->packet);
        av_packet_unref(v->packet);
    }
}

/* whether a stretch of the video is really interlaced: idet over up to count pictures from start seconds on.
 * the totals of pictures idet took as interlaced (top or bottom first) and as progressive, the pictures read and
 * the seconds they spanned (so their own rate can be told from the container's). 0 when read. */
EXPORT int hd_idet(int fd, double start, int count, double *interlaced, double *progressive, int *pictures, double *span,
                   char *error, int length) {
    /* idet first, before anything changes the fields; the scale only keeps the copies out small */
    Video *v = hd_open(fd, start, "idet,scale=16:16", 16, 16, 0, error, length);
    if (!v) return -1;
    uint8_t out[16 * 16 * 3];
    double at = 0, first = 0;
    int n = 0, code = 0;
    while (n < count && (code = hd_next(v, out, &at)) == 1) {
        if (n == 0) first = at;
        n++;
    }
    if (code < 0) say(error, length, "decoding for idet failed", code);
    *interlaced = v->idet[0] + v->idet[1];
    *progressive = v->idet[2];
    *pictures = n;
    *span = n > 1 ? at - first : 0;
    hd_close(v);
    return code < 0 ? code : 0;
}
