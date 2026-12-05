package com.wireview.receiver;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;
import android.util.Range;

final class CodecProbe {
    private static final String TAG = "WireViewCodec";
    private static final java.util.regex.Pattern PERFORMANCE_POINT =
            java.util.regex.Pattern.compile("(\\d+)x(\\d+)@");

    private CodecProbe() {
    }

    static Result findBestAvcDecoder() {
        return findBestAvcDecoder(null);
    }

    static Result findBestAvcDecoder(String preferredName) {
        Result best = null;
        Result preferred = null;
        int listKind = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? MediaCodecList.ALL_CODECS : MediaCodecList.REGULAR_CODECS;
        for (MediaCodecInfo codec : new MediaCodecList(listKind).getCodecInfos()) {
            if (codec.isEncoder()
                    || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && codec.isAlias())
                    || !supportsAvc(codec)) {
                continue;
            }

            try {
                MediaCodecInfo.CodecCapabilities capabilities =
                        codec.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC);
                MediaCodecInfo.VideoCapabilities video = capabilities.getVideoCapabilities();
                boolean supports1080p60 = supportsSizeAndRate(video, 1920, 1080, 60.0);
                final int[] limits = supportedSize(video);
                final int maxWidth = limits[0];
                final int maxHeight = limits[1];
                // MediaCodec does not publish the vendor macroblock budget, and
                // per-size frame rates are unreliable on some Qualcomm
                // decoders, so the host clamps by size only. A zero budget
                // means "unknown" and leaves frame-rate enforcement to the
                // decoder.
                final long maxBlocksPerSecond = 0L;
                String name = codec.getName();
                boolean softwareOnly = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? codec.isSoftwareOnly()
                        : name.startsWith("OMX.google.") || name.startsWith("c2.android.");
                Result candidate = new Result(
                        name,
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && codec.isHardwareAccelerated(),
                        softwareOnly,
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                                && capabilities.isFeatureSupported(
                                        MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency),
                        supports1080p60,
                        maxWidth,
                        maxHeight,
                        maxBlocksPerSecond);
                Log.i(TAG, "AVC decoder: " + candidate.summary());

                if (best == null || candidate.score() > best.score()) {
                    best = candidate;
                }
                if (name.equals(preferredName)) {
                    preferred = candidate;
                }
            } catch (IllegalArgumentException error) {
                Log.w(TAG, "Cannot inspect AVC decoder " + codec.getName(), error);
            }
        }

        if (best == null) {
            best = new Result("未找到 AVC 解码器", false, false, false, false, 0, 0, 0L);
        }
        if (preferredName != null && preferred == null) {
            Log.w(TAG, "Requested AVC decoder is unavailable: " + preferredName);
        } else if (preferred != null) {
            best = preferred;
        }
        Log.i(TAG, "Selected AVC decoder: " + best.summary());
        return best;
    }

    private static boolean supportsAvc(MediaCodecInfo codec) {
        for (String type : codec.getSupportedTypes()) {
            if (MediaFormat.MIMETYPE_VIDEO_AVC.equalsIgnoreCase(type)) {
                return true;
            }
        }
        return false;
    }

    // areSizeAndRateSupported() is conservative and can reject sizes that the
    // codec actually configures successfully. The Qualcomm OMX decoder on the
    // OPD2102, for example, reports 1920x1088 at only 30 FPS and rejects
    // 1920x1080 at 60 FPS even though 1080p60 decodes perfectly. Accept a size
    // when it is within the decoder's real size limit and the codec-wide frame
    // rate range reaches the requested rate.
    static boolean supportsSizeAndRate(
            MediaCodecInfo.VideoCapabilities video, int width, int height, double frameRate) {
        if (video == null) {
            return false;
        }
        try {
            if (video.areSizeAndRateSupported(width, height, frameRate)) {
                return true;
            }
        } catch (RuntimeException ignored) {
            // Fall through to the size and frame-rate checks below.
        }
        final int[] limits = supportedSize(video);
        if (width > limits[0] || height > limits[1]) {
            return false;
        }
        return supportedFrameRate(video, width, height) >= frameRate
                || codecMaximumFrameRate(video) >= frameRate;
    }

    // The generic ranges can be much larger than the real limit: the OPD2102
    // reports widths and heights up to 1920 even though its hardware decoder
    // stops at 1088 lines. Performance points describe actual supported
    // combinations, so prefer the largest point and only fall back to the
    // generic ranges when the codec publishes none.
    private static int[] supportedSize(MediaCodecInfo.VideoCapabilities video) {
        if (video == null) {
            return new int[] {0, 0};
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                final java.util.List<?> points = video.getSupportedPerformancePoints();
                if (points != null && !points.isEmpty()) {
                    int maxWidth = 0;
                    int maxHeight = 0;
                    for (Object point : points) {
                        final java.util.regex.Matcher matcher = PERFORMANCE_POINT.matcher(
                                String.valueOf(point));
                        if (matcher.find()) {
                            maxWidth = Math.max(maxWidth, Integer.parseInt(matcher.group(1)));
                            maxHeight = Math.max(maxHeight, Integer.parseInt(matcher.group(2)));
                        }
                    }
                    if (maxWidth >= 32 && maxHeight >= 32) {
                        return new int[] {maxWidth, maxHeight};
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to the generic ranges below.
        }
        try {
            return new int[] {
                    video.getSupportedWidths().getUpper(),
                    video.getSupportedHeights().getUpper()};
        } catch (RuntimeException ignored) {
            return new int[] {0, 0};
        }
    }

    private static double supportedFrameRate(
            MediaCodecInfo.VideoCapabilities video, int width, int height) {
        try {
            final Range<Double> rates = video.getSupportedFrameRatesFor(width, height);
            if (rates != null && rates.getUpper() != null && rates.getUpper() > 0.0) {
                return rates.getUpper();
            }
        } catch (RuntimeException ignored) {
            // Fall back to the codec-wide range below.
        }
        return codecMaximumFrameRate(video);
    }

    private static double codecMaximumFrameRate(MediaCodecInfo.VideoCapabilities video) {
        try {
            final Range<Integer> rates = video.getSupportedFrameRates();
            if (rates != null && rates.getUpper() != null) {
                return rates.getUpper();
            }
        } catch (RuntimeException ignored) {
            // The codec does not publish a usable frame-rate range.
        }
        return 0.0;
    }

    static final class Result {
        final String name;
        final boolean hardwareAccelerated;
        final boolean softwareOnly;
        final boolean lowLatency;
        final boolean supports1080p60;
        final int maxWidth;
        final int maxHeight;
        final long maxBlocksPerSecond;

        Result(
                String name,
                boolean hardwareAccelerated,
                boolean softwareOnly,
                boolean lowLatency,
                boolean supports1080p60,
                int maxWidth,
                int maxHeight,
                long maxBlocksPerSecond) {
            this.name = name;
            this.hardwareAccelerated = hardwareAccelerated;
            this.softwareOnly = softwareOnly;
            this.lowLatency = lowLatency;
            this.supports1080p60 = supports1080p60;
            this.maxWidth = maxWidth;
            this.maxHeight = maxHeight;
            this.maxBlocksPerSecond = maxBlocksPerSecond;
        }

        boolean hasDecodeLimits() {
            return maxWidth >= 32 && maxHeight >= 32;
        }

        // Conservative client-side check used for diagnostics and a clear
        // error message. A decoder that reports no limits always passes.
        boolean canDecode(int width, int height, int frameRate) {
            if (!hasDecodeLimits()) {
                return true;
            }
            if (width > maxWidth || height > maxHeight) {
                return false;
            }
            if (maxBlocksPerSecond <= 0L) {
                return true;
            }
            final long blocks = ((width + 15L) / 16L) * ((height + 15L) / 16L);
            return blocks * Math.max(1, frameRate) <= maxBlocksPerSecond;
        }

        String limitLabel() {
            return hasDecodeLimits() ? maxWidth + "×" + maxHeight : "未知";
        }

        String summary() {
            return name
                    + " | " + (hardwareAccelerated ? "硬件" : (softwareOnly ? "软件" : "未知实现"))
                    + " | 标准低延迟标记=" + yesNo(lowLatency)
                    + " | 1080p60=" + yesNo(supports1080p60)
                    + " | 上限=" + limitLabel();
        }

        private int score() {
            int score = 0;
            if (hardwareAccelerated) {
                score += 4;
            }
            if (supports1080p60) {
                score += 2;
            }
            if (lowLatency) {
                score += 1;
            }
            // When otherwise tied, prefer the modern Codec2 hardware path. On the tested
            // Qualcomm tablet it starts output immediately, while the legacy OMX path
            // buffers roughly two seconds before the first frame.
            if (hardwareAccelerated && name.startsWith("c2.")) {
                score += 1;
            }
            if (softwareOnly) {
                score -= 8;
            }
            return score;
        }

        private static String yesNo(boolean value) {
            return value ? "是" : "否";
        }
    }
}
