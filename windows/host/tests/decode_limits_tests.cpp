#include "decode_limits.hpp"

#include <cmath>
#include <stdexcept>

int main() {
    using namespace wireview::host;
    const auto require = [](bool condition) {
        if (!condition) {
            throw std::runtime_error("decode limits check failed");
        }
    };
    const auto is = [](const std::pair<std::uint16_t, std::uint16_t>& actual, int width, int height) {
        return actual.first == width && actual.second == height;
    };

    const DecodeLimits unknown{};
    require(!unknown.known());
    require(is(clamp_to_decode_limits(2560, 1440, 60, unknown), 2560, 1440));

    // OPD2102: the single hardware AVC decoder reports 1920x1088 and 489600
    // macroblocks per second, which is exactly 1920x1080 at 60 FPS.
    const DecodeLimits opd2102{1920, 1088, 489600};
    require(opd2102.known());
    require(is(clamp_to_decode_limits(2560, 1440, 60, opd2102), 1920, 1080));
    require(is(clamp_to_decode_limits(1920, 1080, 60, opd2102), 1920, 1080));
    require(is(clamp_to_decode_limits(1280, 720, 60, opd2102), 1280, 720));
    require(is(clamp_to_decode_limits(2000, 1200, 60, opd2102), 1812, 1088));
    require(is(clamp_to_decode_limits(2560, 1600, 60, opd2102), 1740, 1088));
    require(is(clamp_to_decode_limits(3840, 2160, 60, opd2102), 1920, 1080));

    // Android does not expose a trustworthy macroblock budget on this tablet,
    // so it reports the size limit with an unknown (zero) block budget.
    const DecodeLimits opd2102SizeOnly{1920, 1088, 0};
    require(is(clamp_to_decode_limits(2560, 1440, 60, opd2102SizeOnly), 1920, 1080));
    require(is(clamp_to_decode_limits(1920, 1080, 60, opd2102SizeOnly), 1920, 1080));
    require(is(clamp_to_decode_limits(2560, 1600, 60, opd2102SizeOnly), 1740, 1088));

    // The block budget must still be respected when both dimensions fit but
    // the frame rate does not.
    const auto high_refresh = clamp_to_decode_limits(1920, 1080, 120, opd2102);
    require(fits_decode_limits(high_refresh.first, high_refresh.second, 120, opd2102));
    const double source_ratio = 1920.0 / 1080.0;
    const double clamped_ratio = static_cast<double>(high_refresh.first) / high_refresh.second;
    require(std::abs(clamped_ratio - source_ratio) < 0.01);

    const DecodeLimits tiny{64, 64, 4096};
    const auto tiny_result = clamp_to_decode_limits(1920, 1080, 60, tiny);
    require(fits_decode_limits(tiny_result.first, tiny_result.second, 60, tiny));
    require(tiny_result.first % 2U == 0U && tiny_result.second % 2U == 0U);

    return 0;
}
