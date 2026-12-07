package com.fourtrack.demo;

import android.content.Context;
import android.media.*;
import android.net.Uri;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

final class AudioImport {
    private AudioImport() {}

    static short[] decode(Context context, Uri uri) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        try {
            extractor.setDataSource(context, uri, null);
            for (int index = 0; index < extractor.getTrackCount(); index++) {
                MediaFormat format = extractor.getTrackFormat(index);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) continue;
                extractor.selectTrack(index);
                decoder = MediaCodec.createDecoderByType(mime);
                decoder.configure(format, null, null, 0);
                decoder.start();
                return read(extractor, decoder, format);
            }
            throw new IOException("No audio track");
        } finally {
            if (decoder != null) decoder.release();
            extractor.release();
        }
    }

    private static short[] read(MediaExtractor extractor, MediaCodec decoder, MediaFormat format) throws IOException {
        int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int inputEncoding = AudioFormat.ENCODING_PCM_16BIT;
        short[] result = new short[Tape.LIMIT];
        int length = 0;
        long sourceFrame = 0;
        boolean inputDone = false, outputDone = false;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int idle = 0;
        while (!outputDone && length < result.length) {
            if (!inputDone) {
                int input = decoder.dequeueInputBuffer(10000);
                if (input >= 0) {
                    ByteBuffer buffer = decoder.getInputBuffer(input);
                    if (buffer == null) throw new IOException("Decoder input buffer unavailable");
                    int bytes = extractor.readSampleData(buffer, 0);
                    if (bytes < 0) {
                        decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        decoder.queueInputBuffer(input, 0, bytes, Math.max(0, extractor.getSampleTime()), 0);
                        extractor.advance();
                    }
                }
            }
            int output = decoder.dequeueOutputBuffer(info, 10000);
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat actual = decoder.getOutputFormat();
                rate = actual.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                channels = actual.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                if (actual.containsKey(MediaFormat.KEY_PCM_ENCODING)) inputEncoding = actual.getInteger(MediaFormat.KEY_PCM_ENCODING);
                if (rate <= 0 || channels <= 0) throw new IOException("Invalid audio format");
                if (inputEncoding != AudioFormat.ENCODING_PCM_16BIT && inputEncoding != AudioFormat.ENCODING_PCM_FLOAT)
                    throw new IOException("Unsupported decoder output");
                idle = 0;
            } else if (output >= 0) {
                try {
                    ByteBuffer buffer = decoder.getOutputBuffer(output);
                    if (buffer != null && info.size > 0) {
                        buffer.order(ByteOrder.nativeOrder());
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        boolean floating = inputEncoding == AudioFormat.ENCODING_PCM_FLOAT;
                        int bytesPerFrame = channels * (floating ? 4 : 2);
                        while (buffer.remaining() >= bytesPerFrame && length < result.length) {
                            float sum = 0;
                            for (int channel = 0; channel < channels; channel++)
                                sum += floating ? buffer.getFloat() : buffer.getShort() / 32768f;
                            short mono = Tape.sample(sum / channels);
                            sourceFrame++;
                            while (length < result.length && (long) length * rate < sourceFrame * Tape.RATE)
                                result[length++] = mono;
                        }
                    }
                    outputDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    idle = 0;
                } finally {
                    decoder.releaseOutputBuffer(output, false);
                }
            } else if (++idle > 500) {
                throw new IOException("Audio decoder timed out");
            }
        }
        if (length == 0) throw new IOException("Empty audio");
        return Arrays.copyOf(result, length);
    }
}
