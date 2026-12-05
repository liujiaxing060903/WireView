#pragma once

#include <algorithm>
#include <cstdint>
#include <utility>

namespace wireview::host {

// Hardware H.264 decoder budget reported by the Android receiver. A zero
// maximum means that the receiver did not report its capability, in which case
// the host must not change the requested size.
struct DecodeLimits {
    std::uint16_t max_width{};
    std::uint16_t max_height{};
    std::uint32_t max_blocks_per_second{};

    [[nodiscard]] bool known() const noexcept {
        return max_width >= 32U && max_height >= 32U;
    }

    friend bool operator==(const DecodeLimits&, const DecodeLimits&) = default;
};

// H.264 macroblock rate. Android's MediaCodec limits are expressed in 16x16
// blocks per second, and a decoder that reports 1920x1088 with 489600 blocks
// per second can decode exactly 1920x1080 at 60 FPS.
[[nodiscard]] inline std::uint32_t decode_blocks_per_second(
    std::uint32_t width, std::uint32_t height, std::uint32_t frame_rate) noexcept {
    const std::uint32_t blocks_wide = (width + 15U) / 16U;
    const std::uint32_t blocks_high = (height + 15U) / 16U;
    return blocks_wide * blocks_high * frame_rate;
}

[[nodiscard]] inline bool fits_decode_limits(
    std::uint32_t width,
    std::uint32_t height,
    std::uint32_t frame_rate,
    const DecodeLimits& limits) noexcept {
    if (!limits.known() || width < 2U || height < 2U) {
        return true;
    }
    if (width > limits.max_width || height > limits.max_height) {
        return false;
    }
    return limits.max_blocks_per_second == 0U ||
        decode_blocks_per_second(width, height, frame_rate) <= limits.max_blocks_per_second;
}

// Scales the requested size down while preserving its aspect ratio until the
// decoder accepts it. Geometry is always even for NV12 conversion. Returns the
// input unchanged when the receiver reported no limits.
[[nodiscard]] inline std::pair<std::uint16_t, std::uint16_t> clamp_to_decode_limits(
    std::uint16_t width,
    std::uint16_t height,
    std::uint16_t frame_rate,
    const DecodeLimits& limits) noexcept {
    if (width < 2U || height < 2U || !limits.known() ||
        fits_decode_limits(width, height, frame_rate, limits)) {
        return {width, height};
    }

    const auto even = [](std::uint64_t value) {
        return static_cast<std::uint32_t>(std::max<std::uint64_t>(2U, value & ~1ULL));
    };
    const std::uint64_t aspect_width = width;
    const std::uint64_t aspect_height = height;

    std::uint32_t scaled_width = std::min<std::uint32_t>(width, limits.max_width);
    std::uint32_t scaled_height = even(
        static_cast<std::uint64_t>(scaled_width) * aspect_height / aspect_width);
    if (scaled_height > limits.max_height) {
        scaled_height = even(limits.max_height);
        scaled_width = even(
            static_cast<std::uint64_t>(scaled_height) * aspect_width / aspect_height);
    }
    while (scaled_width > 16U && !fits_decode_limits(
            scaled_width, scaled_height, frame_rate, limits)) {
        scaled_width -= 2U;
        scaled_height = even(
            static_cast<std::uint64_t>(scaled_width) * aspect_height / aspect_width);
    }
    return {
        static_cast<std::uint16_t>(scaled_width),
        static_cast<std::uint16_t>(scaled_height)};
}

}  // namespace wireview::host
